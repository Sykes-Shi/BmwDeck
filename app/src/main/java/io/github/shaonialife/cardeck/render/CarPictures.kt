package io.github.shaonialife.cardeck.render

import android.content.Context
import android.os.SystemClock
import io.github.shaonialife.cardeck.SessionController
import io.github.shaonialife.cardeck.bt.TargetDevicePrefs
import io.github.shaonialife.cardeck.input.TouchReports.Contact
import io.github.shaonialife.cardeck.launcher.settings.DisplayPrefs
import io.github.shaonialife.cardeck.projectionHistoryKey
import kotlin.math.roundToInt

/** Stores only hashed vehicle IDs and numeric display settings. No raw calibration touches are persisted. */
internal object CarPictures {
    private fun prefs(context: Context) = context.getSharedPreferences("car_picture_v1", Context.MODE_PRIVATE)
    private fun defaults(context: Context) = CarPicture(DisplayPrefs.baseScale(context), DisplayPrefs.baseFps(context))
    private fun read(context: Context, screen: PictureScreen, slot: String) =
        CarPicture.decode(prefs(context).getString("$slot/${screen.key}", null))

    private fun pending(context: Context, screen: PictureScreen) =
        read(context, screen, "next") ?: read(context, screen, "good") ?: defaults(context)

    private class Active(val geometry: PictureGeometry, @Volatile var picture: CarPicture)
    @Volatile private var active: Active? = null

    @Synchronized
    fun begin(context: Context, observed: String?, selected: String?, width: Int, height: Int,
        declaredArea: ProjectionArea?, profileMode: ProjectionAreaMode): CarPicture {
        end()
        val screen = PictureScreen.of(observed, selected, width, height) ?: return defaults(context)
        val geometry = PictureGeometry(screen, declaredArea, profileMode)
        val saved = pending(context, screen)
        val current = saved.atGeometry(geometry.signature(saved))
        active = Active(geometry, current)
        prefs(context).edit().putInt("width/${screen.car}", width).putInt("height/${screen.car}", height)
            .putString("last", screen.car).putString("next/${screen.key}", current.encode()).apply()
        return current
    }

    @Synchronized
    fun end() {
        active = null
        probe = null
        heldSlots.clear()
        contacts.clear()
    }

    fun runningFps() = active?.picture?.fps

    data class View(
        val screen: PictureScreen, val next: CarPicture, val saved: CarPicture?,
        val applied: CarPicture?, val session: Any?, val label: String, val fallback: ProjectionAreaMode?,
    )

    @Synchronized
    fun view(ctx: Context): View? {
        val connection = active
        val target = TargetDevicePrefs.get(ctx)
        val selected = projectionHistoryKey(target?.address)
        if (target != null && selected == null) return null
        val p = prefs(ctx)
        val car = selected ?: connection?.geometry?.screen?.car ?: p.getString("last", null) ?: return null
        val live = connection?.takeIf { it.geometry.screen.car == car }
        val screen = live?.geometry?.screen ?: run {
            val w = p.getInt("width/$car", 0)
            val h = p.getInt("height/$car", 0)
            if (w <= 0 || h <= 0) return null
            PictureScreen(car, w, h)
        }
        val applied = live?.takeIf { SessionController.videoSender?.hasSentPicture == true }?.picture
        return View(screen, pending(ctx, screen), read(ctx, screen, "good"), applied, live,
            target?.name ?: if (live != null) "当前车机" else "上次车机", live?.geometry?.fallback)
    }

    @Synchronized
    fun currentPreference(ctx: Context): CarPicture? = active?.let { pending(ctx, it.geometry.screen) }

    // The in-car display controls always edit the active screen, even if the phone's target changed.
    private fun editActive(ctx: Context, update: (CarPicture) -> CarPicture): Boolean {
        val owner = active ?: return false
        val screen = owner.geometry.screen
        val next = update(pending(ctx, screen))
        prefs(ctx).edit().putString("next/${screen.key}", next.encode()).apply()
        return true
    }

    @Synchronized
    fun edit(ctx: Context, snapshot: View, change: (CarPicture) -> CarPicture): Boolean {
        val now = view(ctx) ?: return false
        if (!samePictureOwner(snapshot.screen, snapshot.session, now.screen, now.session) || now.next != snapshot.next) return false
        val next = change(now.next)
        prefs(ctx).edit().putString("next/${now.screen.key}", next.encode()).apply()
        return true
    }

    @Synchronized
    fun setScale(ctx: Context, scale: Int): Boolean {
        return editActive(ctx) { it.copy(scale = scale) }
    }

    @Synchronized
    fun setLiveFps(ctx: Context, fps: Int): Boolean {
        if (!editActive(ctx) { it.copy(fps = fps) }) return false
        active?.let { it.picture = it.picture.copy(fps = fps) }
        return true
    }

    @Synchronized
    fun clearFit(ctx: Context, snapshot: View): Boolean {
        if (!edit(ctx, snapshot) { it.copy(fit = null, fitArea = "") }) return false
        active?.takeIf { it === snapshot.session }?.let { it.picture = it.picture.copy(fit = null, fitArea = "") }
        return true
    }

    @Synchronized
    fun confirm(ctx: Context, snapshot: View): Boolean {
        val now = view(ctx) ?: return false
        val current = now.applied ?: return false
        val fallback = now.fallback ?: return false
        if (!samePictureOwner(snapshot.screen, snapshot.session, now.screen, now.session) ||
            current != snapshot.applied || now.next != snapshot.next || !current.geometryMatches(now.next) ||
            runningProbe() != null) return false
        prefs(ctx).edit().putString("good/${now.screen.key}", current.confirmed(fallback).encode())
            .putString("next/${now.screen.key}", current.encode()).apply()
        return true
    }

    @Synchronized
    fun restore(ctx: Context, snapshot: View): Boolean {
        val now = view(ctx) ?: return false
        if (!samePictureOwner(snapshot.screen, snapshot.session, now.screen, now.session) || now.saved != snapshot.saved) return false
        val restored = now.saved ?: defaults(ctx)
        val ok = edit(ctx, snapshot) { restored }
        active?.takeIf { ok && it === now.session }?.let {
            val fit = restored.atGeometry(it.geometry.signature(it.picture))
            it.picture = it.picture.copy(fit = fit.fit, fitArea = fit.fitArea)
        }
        return ok
    }

    private class Run(val owner: Active, val started: Long) {
        val sequence = TargetSequence(TouchFit.targets(owner.geometry.screen, owner.geometry.area(owner.picture)))
        @Volatile var index = 0
    }

    @Volatile private var probe: Run? = null
    private val heldSlots = mutableSetOf<Int>()
    private val contacts = mutableSetOf<Int>()

    @Synchronized
    fun startProbe(ctx: Context, snapshot: View): Any? {
        val owner = active ?: return null
        if (owner !== snapshot.session || snapshot.applied == null || view(ctx) != snapshot ||
            !owner.picture.geometryMatches(snapshot.next) || runningProbe() != null || contacts.isNotEmpty()) return null
        return Run(owner, SystemClock.elapsedRealtime()).also { probe = it }
    }

    private fun runningProbe(): Run? {
        val value = probe ?: return null
        if (value.owner !== active || SystemClock.elapsedRealtime() - value.started > 60_000L) {
            synchronized(this) { if (probe === value) probe = null }
            return null
        }
        return value
    }

    fun targetIndex() = runningProbe()?.index
    fun ownsProbe(token: Any) = runningProbe() === token
    @Synchronized fun validProbe(token: Any) = runningProbe()?.takeIf { it === token }?.sequence?.fit != null
    @Synchronized fun stopProbe(token: Any) { if (probe === token) probe = null }

    /** Explicit preview. Only confirm() makes the transform durable. */
    @Synchronized
    fun preview(token: Any): Boolean {
        val run = runningProbe()?.takeIf { it === token } ?: return false
        val fit = run.sequence.fit ?: return false
        val owner = run.owner
        owner.picture = owner.picture.copy(fit = fit, fitArea = owner.geometry.signature(owner.picture))
        probe = null
        return true
    }

    @Synchronized
    fun touch(contact: Contact): Contact? {
        if (contact.down) contacts += contact.slot else contacts -= contact.slot
        val run = runningProbe()
        if (run != null) {
            if (contact.down) heldSlots += contact.slot else heldSlots -= contact.slot
            val screen = run.owner.geometry.screen
            run.sequence.touch(contact.slot,
                PicturePoint(contact.xPixels.toDouble() / screen.width, contact.yPixels.toDouble() / screen.height), contact.down)
            run.index = run.sequence.index
            return null
        }
        if (contact.slot in heldSlots) {
            if (!contact.down) heldSlots.remove(contact.slot)
            return null
        }
        val owner = active ?: return contact
        val fit = owner.picture.fit ?: return contact
        if (!contact.down && contact.xPixels == 0 && contact.yPixels == 0) return contact
        val screen = owner.geometry.screen
        val p = fit.corrected(PicturePoint(contact.xPixels.toDouble() / screen.width, contact.yPixels.toDouble() / screen.height))
        return contact.copy(
            xPixels = (p.x * screen.width).roundToInt().coerceIn(0, screen.width - 1),
            yPixels = (p.y * screen.height).roundToInt().coerceIn(0, screen.height - 1),
        )
    }
}
