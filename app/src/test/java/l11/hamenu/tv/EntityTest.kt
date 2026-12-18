package l11.hamenu.tv

import org.junit.Test
import l11.hamenu.tv.HaEntity
import org.json.JSONArray
class EntityTest {
    @Test fun templateUsesBothLabels() {
        val t = HaEntity.template("tv_menu", "fav \"x\" ') }}")
        check("label_entities(\"tv_menu\")" in t)
        check("label_entities(\"fav \\\"x\\\" ') }}\")" in t)
        check("LABEL__" !in t)
    }

    @Test fun checks() {
    val arr = JSONArray("""[
      {"id":"select.scene","state":"a","options":["a","b","c"]},
      {"id":"input_select.scene","state":"c","options":["a","b","c"]},
      {"id":"input_number.level","state":"0.3","min":0,"max":0.5,"step":0.1},
      {"id":"number.level","state":"0.5","min":0,"max":0.5,"step":0.1},
      {"id":"climate.room","state":"heat","features":1,"temperature":20.5,"current_temperature":19,"min":5,"max":30,"step":0.5,"hvac_modes":["heat","off"]},
      {"id":"climate.band","state":"heat_cool","features":2,"target_low":20,"target_high":24,"min":5,"max":24.5,"step":1},
      {"id":"climate.readonly","state":"heat","features":0,"temperature":20,"min":5,"max":30},
      {"id":"sensor.temp","state":"12"},
      {"id":"select.unavailable","state":"unavailable","options":["a","b"]}
    ]""")
    val items = HaEntity.parseList(arr).associateBy { it.id }
    fun get(id: String) = items.getValue(id)
    check(get("select.scene").kind == HaEntity.Kind.SELECT)
    check(get("select.scene").adjusted(-1)?.state == "c")
    check(get("input_select.scene").adjusted(1)?.state == "a")
    check(get("input_number.level").adjusted(1)?.state == "0.4")
    check(get("number.level").adjusted(1) == null)
    check(get("climate.room").adjusted(1)?.temperature == 21.0)
    check(get("climate.room").adjusted(-1)?.temperature == 20.0)
    check(get("climate.room").hvacModes == listOf("heat","off"))
    check(get("climate.band").adjusted(1)?.targetLow == 20.5)
    check(get("climate.band").adjusted(1)?.targetHigh == 24.5)
    check(get("climate.readonly").adjusted(1) == null)
    check(get("sensor.temp").kind == HaEntity.Kind.READONLY)
    check(get("select.unavailable").adjusted(1) == null)
    println("13 entity control checks passed")
}
}
