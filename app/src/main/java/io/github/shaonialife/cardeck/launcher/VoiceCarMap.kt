package io.github.shaonialife.cardeck.launcher

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import io.github.shaonialife.cardeck.net.BixbyNetworkPolicy
import io.github.shaonialife.cardeck.util.Bg
import io.github.shaonialife.cardeck.shizuku.Shell
import java.util.concurrent.atomic.AtomicLong

/** Only the visible, single-app root belonging to the current phone user may be moved. */
internal fun visibleVoiceMapTask(stacks: String, display: Int, user: Int): Int? {
    for (block in voiceRootHeader.split(stacks).drop(1)) {
        val lines = block.lineSequence().iterator()
        val root = voiceRoot.find(lines.next()) ?: continue
        if (root.groupValues[2].toIntOrNull() != display || root.groupValues[3].toIntOrNull() != user) continue
        val leaf = lines.asSequence().map(String::trim).filter { it.startsWith("taskId=") }.singleOrNull() ?: continue
        val task = voiceMapLeaf.matchEntire(leaf) ?: continue
        if (task.groupValues[1] != root.groupValues[1] || task.groupValues[2].toIntOrNull() != user) continue
        return task.groupValues[1].toIntOrNull()
    }
    return null
}

private val voiceRootHeader = Regex("""(?m)^(?:RootTask|Stack) id=""")
private val voiceRoot = Regex("""^(\d+)\b.*?\bdisplayId=(\d+)\s+userId=(\d+)\b""")
private val voiceMapLeaf = Regex("""taskId=(\d+): com\.baidu\.naviauto/\S+\s+.*?\buserId=(\d+)\s+visible=true\s+topActivity=ComponentInfo\{com\.baidu\.naviauto/[^}]+\}.*""")

/** Include Baidu tasks behind the assistant, launcher or another phone window. */
internal fun phoneVoiceMapTasks(stacks: String, user: Int): Set<Int> = buildSet {
    for (block in voiceRootHeader.split(stacks).drop(1)) {
        val lines = block.lineSequence().iterator()
        val root = voiceRoot.find(lines.next()) ?: continue
        if (root.groupValues[2] != "0" || root.groupValues[3].toIntOrNull() != user) continue
        lines.asSequence().map(String::trim).forEach { row ->
            if (row.startsWith("taskId=") && row.substringAfter(": ").startsWith("${BaiduCruise.PACKAGE}/")) {
                row.substringAfter("taskId=").substringBefore(':').toIntOrNull()?.let(::add)
            }
        }
    }
}

/** A previously present phone route can reappear unchanged when a weather request dismisses Bixby. */
internal fun acceptPhoneVoiceMap(existing: Boolean, carTask: Boolean, freshAction: String?,
                                guidance: Boolean, settled: Boolean, wasHome: Boolean = false,
                                appearedDuringWake: Boolean = false): Boolean = when {
    freshAction == "other_map_action" -> false
    freshAction == "navigate" -> true
    (carTask || wasHome || appearedDuringWake) && freshAction == "map_link" && settled && guidance -> true
    existing -> false
    else -> guidance
}

/** The launcher's MapsActivity may still be visible while Baidu creates its navigation task. */
internal fun hasBaiduNavigationIntent(activities: String, activity: BaiduMapActivity): Boolean {
    var matching = false
    for (raw in activities.lineSequence()) {
        val line = raw.trimStart()
        if (line.startsWith("Display") || line.startsWith("* Hist")) {
            matching = line.startsWith("* Hist") && line.contains(activity.component) &&
                Regex("""\bt${activity.taskId}\b""").containsMatchIn(line)
        } else if (matching && line.startsWith("Intent {")) {
            if (line.contains(" act=com.baidu.map.act.navigate_page ")) return true
            matching = false
        }
    }
    return false
}

/** Only identity and visibility fields are sampled. A configured assistant alone is not a wake. */
internal fun physicalBixbyShown(snapshot: String, user: Int): Boolean? {
    val pkg = BixbyNetworkPolicy.PACKAGE
    var phoneDisplay = false
    var sawPhone = false
    var serviceUser = false
    var bixbyService = false
    var session = false
    for (raw in snapshot.lineSequence()) {
        val line = raw.trim()
        when {
            line.startsWith("Display: mDisplayId=") || line.startsWith("Display #") -> {
                val number = line.substringAfter("mDisplayId=", line.substringAfter('#')).takeWhile(Char::isDigit)
                phoneDisplay = number == "0"
                if (phoneDisplay) sawPhone = true
            }
            phoneDisplay && line.startsWith("mCurrentFocus=") -> {
                if (line.contains(" u$user $pkg/") || line.endsWith(" u$user $pkg}")) return true
            }
            line.startsWith("mUser=") -> {
                serviceUser = line.substringAfter('=').toIntOrNull() == user
                bixbyService = false
                session = false
            }
            line.startsWith("mComponent=") -> {
                bixbyService = line.substringAfter('=').substringBefore('/') == pkg
                session = false
            }
            line == "Active session:" -> session = serviceUser && bixbyService
            line == "mShown=true" && session -> return true
        }
    }
    return if (sawPhone || serviceUser) false else null
}

/**
 * A resume event names the Bixby component, user and task, but has no display.
 * Pair it with the same task's nearby placement event so a short, already-dismissed
 * handset session can still start the strict navigation watcher.
 */
internal fun confirmedPhoneBixbyResume(rows: String, user: Int, since: Long, until: Long): Long? {
    data class Event(val at: Long, val kind: String, val user: Int, val task: Int, val display: Int)
    val events = rows.lineSequence().mapNotNull { line ->
        val parts = line.trim().split(' ')
        if (parts.size != 5) return@mapNotNull null
        val at = parts[0].toBigDecimalOrNull()?.movePointRight(3)?.toLong() ?: return@mapNotNull null
        if (at !in since..until) return@mapNotNull null
        Event(at, parts[1], parts[2].toIntOrNull() ?: return@mapNotNull null,
            parts[3].toIntOrNull() ?: return@mapNotNull null, parts[4].toIntOrNull() ?: return@mapNotNull null)
    }.toList()
    return events.asReversed().firstOrNull { resume ->
        if (resume.kind != "bixby" || resume.user != user || resume.task <= 0) return@firstOrNull false
        val nearby = events.filter { it.kind == "place" && it.task == resume.task &&
            (it.user == user || it.user == -1) && kotlin.math.abs(it.at - resume.at) <= 1500L }
        nearby.isNotEmpty() && nearby.all { it.display == 0 }
    }?.at
}

internal object VoiceCarMap {
    private val latest = AtomicLong()
    private const val STACKS = "timeout 2 am stack list"
    private const val ACTIVITIES = "dumpsys -t 2 activity activities"
    private const val WINDOW_MS = 45_000L
    private val requestLock = Any()
    private var explicitGeneration = -1L
    private var explicitOwner = -1L
    private const val PHONE_WAKE =
        "dumpsys -t 1 window displays | grep -E '^[[:space:]]*(Display(:[[:space:]]*mDisplayId=| #[0-9]+)|mCurrentFocus=.* u[0-9]+ com[.]samsung[.]android[.]bixby[.]agent[/}])'; " +
        "dumpsys -t 1 voiceinteraction | grep -E '^[[:space:]]*(mUser=|mComponent=|Active session:|mShown=)' || true"

    /** Deck initiated wakes already have the exact before/after baseline. The phone watcher yields to them. */
    fun openAndFollow(context: Context, generation: Long?, live: () -> Boolean, log: (String) -> Unit, open: () -> Boolean) {
        if (generation == null) {
            open()
            return
        }
        val owner = synchronized(requestLock) {
            latest.incrementAndGet().also { explicitOwner = it; explicitGeneration = generation }
        }
        try {
            val request = baseline(context, generation, owner)
            if (open() && request != null) follow(context, request, live, log)
        } finally {
            synchronized(requestLock) {
                if (explicitOwner == owner) explicitGeneration = -1L
            }
        }
    }

    // logcat receives only these event tags. awk returns a timestamp, never a window title.
    private fun sinceEpoch(after: Long): String = "${after / 1000}.${(after % 1000).toString().padStart(3, '0')}"

    private fun confirmEndedPhoneWake(after: Long, user: Int): Long? {
        // Only timestamps, numeric identities and a literal event kind leave the device-side filter.
        val command = "timeout 2 logcat -b events -v threadtime -v epoch -d -T ${sinceEpoch(after)} " +
            "-s wm_resume_activity:I wm_task_to_front:I wm_focused_root_task:I wm_task_moved:I 2>/dev/null | " +
            """awk '{ t=$1; l=$0; sub(/^[^\[]*\[/,"",l); sub(/\].*$/,"",l); split(l,a,",");
                if($0~/wm_resume_activity *:/ && a[4]~/^com[.]samsung[.]android[.]bixby[.]agent\//) print t,"bixby",a[1],a[3],-1;
                else if($0~/wm_task_to_front *:/) print t,"place",a[1],a[2],a[3];
                else if($0~/wm_focused_root_task *:/) print t,"place",a[1],a[3],a[2];
                else if($0~/wm_task_moved *:/) print t,"place",-1,a[1],a[3] }'"""
        val read = Shell.exec(command, 2500)
        return if (read.ok) confirmedPhoneBixbyResume(read.output, user, after, System.currentTimeMillis()) else null
    }

    private fun waitForWakeHint(after: Long): Long? {
        val since = sinceEpoch(after)
        val signal = "Focus entering .*([.]bixby[.]agent/|VoiceInteraction)|,com[.]samsung[.]android[.]bixby[.]agent/"
        val read = Shell.exec("timeout 7 logcat -b events -v epoch -T $since -m 1 -e '$signal' " +
            "-s input_focus:I wm_set_resumed_activity:I wm_resume_activity:I 2>/dev/null | " +
            "awk '/input_focus *:|wm_set_resumed_activity *:|wm_resume_activity *:/ {print \$1; exit}'", 8500)
        val stamp = read.output.trim().toDoubleOrNull()?.let { (it * 1000).toLong() }
        return stamp?.takeIf { it in after..System.currentTimeMillis() }
    }

    /** Request evidence only for a specific car-map task; destination/intent data never leaves the shell. */
    private fun newRouteAction(after: Long, user: Int, task: Int): String? {
        val since = sinceEpoch(after)
        val command = "timeout 2 logcat -b events -v epoch -d -T $since -s wm_new_intent:I wm_create_activity:I 2>/dev/null | " +
            "awk -F '\\[' -v user=$user -v task=$task '{split(\$2,a,\",\"); " +
            "if (a[1]!=user || a[3]!=task || a[4]!~/^com[.]baidu[.]naviauto\\//) next; " +
            "if (a[5]==\"com.baidu.map.act.navigate_page\") {print \"navigate\";exit} " +
            "if (a[5]==\"android.intent.action.VIEW\" && a[7]~/^baidumap:\\/\\/map\\//) {" +
            "if (a[7]~/^baidumap:\\/\\/map\\/(navi|direction)(\\/common)?[?].+/) {print \"navigate\";exit} " +
            "if (a[7]~/^baidumap:\\/\\/map\\/[.][.][.]$/) link=1; else other=1}} " +
            "END{if(other)print \"other_map_action\";else if(link)print \"map_link\"}'"
        val result = Shell.exec(command, 2000)
        return if (result.ok) result.output.lineSequence().firstOrNull() else null
    }

    /** Samsung can open Bixby using the phone side key or hotword without sending a car input event. */
    fun observePhone(context: Context, generation: Long, log: (String) -> Unit) {
        if (!Build.MANUFACTURER.equals("samsung", ignoreCase = true) || VirtualLauncher.mapDisplayId <= 0) return
        val app = context.applicationContext
        val power = app.getSystemService(PowerManager::class.java)
        Bg.run("physical-bixby") {
            val user = Shell.exec("timeout 2 am get-current-user", 2500).output.trim().toIntOrNull() ?: return@run
            var wasShown: Boolean? = null
            var lastWake = 0L
            var announced = false
            while (VirtualLauncher.isCurrentSession(generation)) {
                if (!VirtualLauncher.isMapPackage(BaiduCruise.PACKAGE) || VirtualLauncher.outputSuspended || power?.isInteractive == false) {
                    wasShown = false
                    SystemClock.sleep(1800)
                    continue
                }
                if (!announced) {
                    log("BMW-VOICE-MAP: 手机 Bixby 导航接续已就绪")
                    announced = true
                }
                val began = System.currentTimeMillis()
                val stacks = Shell.exec(STACKS, 2500)
                val before = stacks.output.takeIf { stacks.ok && voiceRootHeader.containsMatchIn(it) }
                val phoneTasks = phoneVoiceMapTasks(before.orEmpty(), user)
                val priorHomes = readPhoneVoiceMapScenes(phoneTasks).filterValues { it == PhoneVoiceMapScene.HOME }.keys
                val hint = waitForWakeHint(began)
                if (VirtualLauncher.outputSuspended) continue
                if (!VirtualLauncher.isCurrentSession(generation)) break
                val sampledAt = System.currentTimeMillis()
                val state = Shell.exec(PHONE_WAKE, 3000)
                val shown = if (state.ok) physicalBixbyShown(state.output, user) else null
                val endedWake = if (shown != true && hint != null) confirmEndedPhoneWake(began, user) else null
                val visibleWake = shown == true && (wasShown == false || hint != null && sampledAt - lastWake > 5_000L)
                if (visibleWake || endedWake != null && endedWake > lastWake) {
                    lastWake = sampledAt
                    val sequence = synchronized(requestLock) {
                        if (generation == explicitGeneration) null else latest.incrementAndGet()
                    }
                    if (sequence != null) {
                        val request = baseline(app, generation, sequence, before, hint ?: endedWake ?: sampledAt, priorHomes)
                        if (request != null) {
                            log("BMW-VOICE-MAP: 已检测到手机 Bixby，等待百度汽车版导航")
                            Bg.run("physical-bixby-route") {
                                follow(app, request, { VirtualLauncher.isCurrentSession(generation) }, log, requireGuidance = true)
                            }
                        }
                    }
                }
                if (shown != null) wasShown = shown
                // A build with restricted system event logs should not spin when logcat immediately exits.
                if (hint == null && sampledAt - began < 5_000L) SystemClock.sleep(5000)
            }
        }
    }
    internal data class Request(val sequence: Long, val generation: Long, val display: Int, val scene: Long,
                                val navigation: Long, val user: Int, val previousPhoneTask: Int?,
                                val previouslyOnPlainMap: Boolean, val previousCarTask: Int?, val started: Long,
                                val phoneTasks: Set<Int>, val wakeMillis: Long, val priorHomes: Set<Int>,
                                val duringWake: Set<Int>)

    /** Take the baseline before opening Bixby, on the voice worker. */
    fun prepare(context: Context, generation: Long): Request? = baseline(context, generation, latest.incrementAndGet())

    private fun baseline(context: Context, generation: Long, sequence: Long, priorStacks: String? = null,
                         wakeMillis: Long = System.currentTimeMillis(), priorHomes: Set<Int> = emptySet()): Request? {
        val display = VirtualLauncher.mapDisplayId
        if (display <= 0 || !VirtualLauncher.isCurrentSession(generation) ||
            VirtualLauncher.defaultMapComponent(context)?.packageName != BaiduCruise.PACKAGE ||
            !VirtualLauncher.isMapPackage(BaiduCruise.PACKAGE)) return null
        val user = Shell.exec("timeout 2 am get-current-user", 2500).output.trim().toIntOrNull() ?: return null
        val snapshot = Shell.exec(STACKS, 2500)
        if (!snapshot.ok || !voiceRootHeader.containsMatchIn(snapshot.output)) return null
        val previous = visibleVoiceMapTask(snapshot.output, 0, user)
        val baseline = if (previous != null) Shell.exec(ACTIVITIES, 3000).output else ""
        val phone = phoneBaiduAutoActivity(baseline)
        val plainMap = phone != null && phone.taskId == previous && !hasBaiduNavigationIntent(baseline, phone) &&
            VirtualLauncher.readCommuteGuidance(phone, 0) == CommuteGuidance.NONE
        val currentTasks = phoneVoiceMapTasks(snapshot.output, user)
        val beforeTasks = priorStacks?.let { phoneVoiceMapTasks(it, user) }
        val duringWake = if (beforeTasks == null) emptySet() else currentTasks - beforeTasks
        return Request(sequence, generation, display, VirtualLauncher.presentationRevision(), VirtualLauncher.navigationRevision(),
            user, previous, plainMap, visibleVoiceMapTask(priorStacks.orEmpty(), display, user) ?: visibleVoiceMapTask(snapshot.output, display, user),
            SystemClock.elapsedRealtime(), currentTasks + beforeTasks.orEmpty(), wakeMillis, priorHomes, duringWake)
    }

    /** Keep the actual navigation task and its destination. Do not replay a map launcher or a route intent. */
    fun follow(context: Context, request: Request, live: () -> Boolean, log: (String) -> Unit) =
        follow(context, request, live, log, requireGuidance = false)

    private fun follow(context: Context, request: Request, live: () -> Boolean, log: (String) -> Unit, requireGuidance: Boolean) {
        fun current() = !VirtualLauncher.outputSuspended && latest.get() == request.sequence && live() && VirtualLauncher.isCurrentSession(request.generation) &&
            VirtualLauncher.mapDisplayId == request.display && VirtualLauncher.presentationRevision() == request.scene &&
            VirtualLauncher.navigationRevision() == request.navigation && VirtualLauncher.isMapPackage(BaiduCruise.PACKAGE)
        var observed: Int? = null
        var observedSince = 0L
        var lastEventRead = 0L
        var freshAction: String? = null
        var panelSample = 0
        val panelDelays = if (requireGuidance) longArrayOf(2_000L, 5_000L, 9_000L, 15_000L, 23_000L, 34_000L, 41_000L)
            else longArrayOf(2_000L, 9_000L, 21_000L)
        while (current() && SystemClock.elapsedRealtime() - request.started < WINDOW_MS) {
            val stacks = Shell.exec(STACKS, 2500)
            val task = visibleVoiceMapTask(stacks.output, 0, request.user)
            if (observed != task) {
                lastEventRead = 0L
                freshAction = null
                panelSample = 0
                observed = task
                observedSince = SystemClock.elapsedRealtime()
            }
            if (stacks.ok && task != null && (requireGuidance || task != request.previousPhoneTask || request.previouslyOnPlainMap)) {
                val activities = Shell.exec(ACTIVITIES, 3000).output
                val activity = phoneBaiduAutoActivity(activities)
                // Some Baidu builds consume the URI in-place with an opaque rendering surface.
                // Return only the very same task that vacated our display, after its launch settles.
                val age = SystemClock.elapsedRealtime() - observedSince
                val owned = task == request.previousCarTask
                if (activity?.taskId != task || activity.component.contains("SlashActivity")) {
                    SystemClock.sleep(850)
                    continue
                }
                // View hierarchy dumps run on the map app's UI thread. Bound them for slow devices.
                val navigationIntent = hasBaiduNavigationIntent(activities, activity)
                val panel = if ((!owned || requireGuidance) && !navigationIntent && panelSample < panelDelays.size && age >= panelDelays[panelSample]) {
                    panelSample++
                    if (requireGuidance) readPhoneVoiceMapScenes(setOf(task))[task] == PhoneVoiceMapScene.GUIDANCE
                    else VirtualLauncher.readCommuteGuidance(activity, 0) != CommuteGuidance.NONE
                } else false
                if (requireGuidance && freshAction != "navigate" && SystemClock.elapsedRealtime() - lastEventRead >= 2_000L) {
                    lastEventRead = SystemClock.elapsedRealtime()
                    newRouteAction(request.wakeMillis, request.user, task)?.let { freshAction = it }
                }
                val accepted = if (requireGuidance) {
                    acceptPhoneVoiceMap(task in request.phoneTasks, owned, freshAction, navigationIntent || panel, age >= 2_000L, task in request.priorHomes, task in request.duringWake)
                } else (owned && age >= 8_000L) || navigationIntent || panel
                if (accepted &&
                    VirtualLauncher.defaultMapComponent(context)?.packageName == BaiduCruise.PACKAGE && current()) {
                    val reason = when {
                        requireGuidance && freshAction != null -> "fresh_$freshAction"
                        navigationIntent -> "navigation_intent"
                        panel -> "guide_panel"
                        else -> "original_car_task"
                    }
                    val finalStacks = Shell.exec(STACKS, 2500)
                    if (!current() || !finalStacks.ok || visibleVoiceMapTask(finalStacks.output, 0, request.user) != task) return
                    val received = VirtualLauncher.receiveVoiceMap(task, request.display, ::current)
                    log("BMW-VOICE-MAP: 百度汽车版任务归还地图屏 received=$received reason=$reason task=$task display=${request.display}")
                    return
                }
            }
            SystemClock.sleep(850)
        }
        if (current()) log("BMW-VOICE-MAP: 语音窗口结束，手机未出现可接续的百度汽车版任务")
    }
}
