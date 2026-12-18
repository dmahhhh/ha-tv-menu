package l11.hamenu.tv

import org.junit.Test
import l11.hamenu.tv.*
import org.json.JSONObject
import org.json.JSONArray
class CameraMenuTest {
    @Test fun checks() {
 val e = HaEntity.parseList(JSONArray("""[{"id":"camera.front_door","name":"Front door","favorite":true,"state":"idle"}]""")).single()
 check(e.kind == HaEntity.Kind.CAMERA)
 check(MenuCategory.forEntity(e) == MenuCategory.CAMERAS)
 check(MenuCategory.favorites(listOf(e)).single().id == e.id)
 val c = EntityCustomization.parse(JSONObject("""{"alias":"Front door","icon":"camera","rank":1}"""))
 check(c.camera.isEmpty())
 val d = EntityCustomization.parse(JSONObject("""{"alias":"Front door","icon":"camera","rank":1,"camera":"front_door"}"""))
 check(d.applyTo(e).frigateCamera == "front_door")
 check(d.applyTo(e).id == e.id)
 check(EntityCustomization.parse(d.json()) == d)
 check(runCatching { EntityCustomization.parse(JSONObject("""{"alias":"","icon":"","rank":0,"camera":"https://other-host/stream"}""")) }.isFailure)
 println("8 camera menu and backward compatibility checks passed")
}
}
