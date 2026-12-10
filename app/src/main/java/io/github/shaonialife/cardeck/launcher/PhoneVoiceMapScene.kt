package io.github.shaonialife.cardeck.launcher

import io.github.shaonialife.cardeck.shizuku.Shell

internal enum class PhoneVoiceMapScene { HOME, GUIDANCE, UNKNOWN }

/** Filter the Baidu view tree on-device to geometry, visibility and a few resource names only. */
private val viewFilter = """awk '
/^TASK / {print; next}
/DUMP TIMEOUT/ {print "timeout";next}
match(${'$'}0,/[^[:space:]]+[{][[:xdigit:]]+ [VGI][^ ]* +[^ ]+ +-?[0-9]+,-?[0-9]+--?[0-9]+,-?[0-9]+/) {
 depth=RSTART-1
 if(substr(${'$'}0,1,depth)!~/^[[:space:]]*${'$'}/)next
 split(substr(${'$'}0,RSTART,RLENGTH),f,/ +/)
 id="-"
 if(match(${'$'}0,/app:id\/(ba_home_search_box_input|ba_home_search_box_tab_container|ba_guide_panel_bg|ba_pro_navi_toolbar_main_exit|bnav_rg_icar_guide_panel_container|bnav_rg_default_guide_panel_corner_container)[} ]/))id=substr(${'$'}0,RSTART+7,RLENGTH-8)
 print depth,substr(f[2],1,1),f[4],id
}'"""

private val geometry = Regex("""(-?\d+),(-?\d+)-(-?\d+),(-?\d+)""")

internal fun phoneVoiceMapScene(rows: String, task: Int): PhoneVoiceMapScene {
    if (rows.lineSequence().any { it == "timeout" }) return PhoneVoiceMapScene.UNKNOWN
    var target = false
    val parents = mutableListOf<Pair<Int, Boolean>>()
    val visible = mutableSetOf<String>()
    for (line in rows.lineSequence()) {
        if (line.startsWith("TASK ")) {
            target = line.contains(" id=$task ") && Regex("""\bdisplayId=0\b""").containsMatchIn(line)
            parents.clear()
            continue
        }
        if (!target) continue
        val row = line.split(' ', limit = 4)
        if (row.size != 4) continue
        val depth = row[0].toIntOrNull() ?: continue
        val bounds = geometry.matchEntire(row[2])?.groupValues ?: continue
        while (parents.isNotEmpty() && parents.last().first >= depth) parents.removeAt(parents.lastIndex)
        val drawn = row[1] == "V" && parents.lastOrNull()?.second != false &&
            bounds[3].toInt() > bounds[1].toInt() && bounds[4].toInt() > bounds[2].toInt()
        parents.add(depth to drawn)
        if (drawn && row[3] != "-") visible += row[3]
    }
    val home = "ba_home_search_box_input" in visible && "ba_home_search_box_tab_container" in visible
    val guide = "ba_pro_navi_toolbar_main_exit" in visible && "ba_guide_panel_bg" in visible &&
        ("bnav_rg_icar_guide_panel_container" in visible || "bnav_rg_default_guide_panel_corner_container" in visible)
    return when {
        home && !guide -> PhoneVoiceMapScene.HOME
        guide && !home -> PhoneVoiceMapScene.GUIDANCE
        else -> PhoneVoiceMapScene.UNKNOWN
    }
}

internal fun readPhoneVoiceMapScenes(tasks: Set<Int>): Map<Int, PhoneVoiceMapScene> {
    if (tasks.isEmpty()) return emptyMap()
    val result = Shell.exec("dumpsys -t 2 activity com.baidu.naviauto/com.baidu.baidumaps.MapsActivity | $viewFilter", 2800L)
    return if (result.ok) tasks.associateWith { phoneVoiceMapScene(result.output, it) } else emptyMap()
}
