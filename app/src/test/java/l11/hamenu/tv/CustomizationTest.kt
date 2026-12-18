package l11.hamenu.tv

import org.junit.Test
import l11.hamenu.tv.*
import org.json.JSONObject
import org.json.JSONArray
class CustomizationTest {
    @Test fun checks() {
 val e = HaEntity.parseList(JSONArray("""[{"id":"light.test","name":"Original","favorite":true},{"id":"switch.one","name":"A","favorite":true},{"id":"switch.two","name":"B","favorite":true},{"id":"switch.three","name":"C","favorite":true},{"id":"switch.four","name":"D","favorite":true},{"id":"sensor.one","name":"Not a favorite"}]"""))
 val changes = JSONObject("""{"light.test":{"alias":"TV Licht","icon":"light","rank":1},"switch.four":{"alias":"","icon":"","rank":2}}""")
 val data = EntityCustomization.merged(JSONObject(), changes)
 val updated = e.map { EntityCustomization.forId(data,it.id).applyTo(it) }
 check(updated.first{it.id=="light.test"}.name=="TV Licht")
 check(updated.first{it.id=="light.test"}.menuIcon=="light")
 check(MenuCategory.favorites(updated).map{it.id}==listOf("light.test","switch.four","switch.one"))
 check(MenuCategory.favorites(updated,5).size==5)
 check(MenuCategory.favorites(updated,1).size==1)
 check(MenuCategory.favorites(updated,20).none{it.id=="sensor.one"})
 val reset=EntityCustomization.merged(data,JSONObject("""{"light.test":{"alias":"","icon":"","rank":0}}"""))
 check(!reset.has("light.test") && reset.has("switch.four"))
 check(runCatching{EntityCustomization.merged(data,JSONObject("""{"light.test":{"alias":"bad","icon":"invalid","rank":0}}"""))}.isFailure)
 check(runCatching{EntityCustomization.merged(data,JSONObject("""{"light.test":{"alias":"bad","icon":"","rank":21}}"""))}.isFailure)
 check(runCatching{EntityCustomization.merged(data,JSONObject("""{"invalid":{"alias":"bad","icon":"","rank":0}}"""))}.isFailure)
 println("10 customization and favorite-limit checks passed")
}
}
