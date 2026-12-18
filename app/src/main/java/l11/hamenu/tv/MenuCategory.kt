package l11.hamenu.tv

/** Stable category order. Each labelled entity appears in exactly one category. */
enum class MenuCategory(val title: Int, val icon: String, val tint: Int) {
    LIGHTS(R.string.cat_lights, "light", 0xffffce66.toInt()),
    CLIMATE(R.string.cat_climate, "thermometer", 0xffff987b.toInt()),
    SWITCHES(R.string.cat_switches, "power", 0xff81d7b4.toInt()),
    COVERS(R.string.cat_covers, "blinds", 0xff8dbbff.toInt()),
    SCENES(R.string.cat_scenes, "sparkles", 0xffc7a6ff.toInt()),
    CAMERAS(R.string.cat_cameras, "camera", 0xff8dbbff.toInt()),
    OTHER(R.string.cat_other, "sliders", 0xffb6c0d0.toInt());

    companion object {
        fun forEntity(e: HaEntity): MenuCategory = when (e.kind) {
            HaEntity.Kind.LIGHT -> LIGHTS
            HaEntity.Kind.CLIMATE -> CLIMATE
            HaEntity.Kind.TOGGLE -> SWITCHES
            HaEntity.Kind.COVER -> COVERS
            HaEntity.Kind.TRIGGER -> SCENES
            HaEntity.Kind.CAMERA -> CAMERAS
            else -> OTHER
        }
        fun favorites(entities: List<HaEntity>, limit: Int = 3): List<HaEntity> = entities.filter { it.favorite }
            .sortedWith(compareBy({ if (it.favoriteRank in 1..20) it.favoriteRank else 21 }, { it.name.lowercase() }, { it.id })).take(limit.coerceIn(1, 20))
        fun visible(entities: List<HaEntity>): List<MenuCategory> = values().filter { cat -> entities.any { forEntity(it) == cat } }
    }
}
