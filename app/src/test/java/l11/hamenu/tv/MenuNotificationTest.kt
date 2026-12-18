package l11.hamenu.tv

import org.junit.Test
import l11.hamenu.tv.HaEntity
import l11.hamenu.tv.MenuCategory
import l11.hamenu.tv.NotificationRequest
import org.json.JSONArray
class MenuNotificationTest {
    @Test fun checks() {
 val entries=HaEntity.parseList(JSONArray("""[
  {"id":"light.tv","name":"D","favorite":true,"state":"on"},
  {"id":"climate.room","name":"A","favorite":true,"state":"heat"},
  {"id":"switch.plug","name":"B","favorite":true,"state":"on"},
  {"id":"cover.blinds","name":"C","favorite":true,"state":"open"},
  {"id":"scene.evening","name":"E","state":"off"},
  {"id":"input_select.mode","name":"F","state":"normal"}
 ]"""))
 check(MenuCategory.favorites(entries).map{it.name} == listOf("A","B","C"))
 check(MenuCategory.visible(entries).size==6)
 check(MenuCategory.forEntity(entries.first{it.id=="input_select.mode"})==MenuCategory.OTHER)
 check(MenuCategory.visible(entries.take(0)).isEmpty())
 val request=NotificationRequest.parse("""{"title":"Dryer","message":"Ready","duration":20,"position":"bottom_left","color":"#FFAA66","icon":"mdi:dryer","pause":true,"sound":true,"image_url":"http://frigate.example.test:5000/api/front_door/latest.jpg"}""")!!
 check(request.title=="Dryer" && request.message=="Ready")
 check(request.duration==20 && request.position=="bottom_left")
 check(request.icon=="dryer" && request.color=="#FFAA66")
 check(request.pause && request.sound && request.imageUrl!!.startsWith("http://"))
 val invalid=NotificationRequest.parse("""{"duration":300,"position":"xyz","color":"blue","image_url":"file:///secret"}""")!!
 check(invalid.duration==120 && invalid.position=="top_right" && invalid.color=="#8DBDFF" && invalid.imageUrl==null)
 check(NotificationRequest.parse("garbage")==null)
 check(NotificationRequest.parse("{}")?.pause==false)
 check(NotificationRequest.parse("{}")?.duration==10)
 println("12 menu and notification checks passed")
}
}
