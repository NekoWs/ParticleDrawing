package work.nekow.particledrawing.api

// 实体公式属性。实体缺失时各分量为 0。
enum class EntityProp(val wire: String) {
    X("pos.x"), Y("pos.y"), Z("pos.z"),
    POS("pos"),
    EXISTS("exists"),
    /** 水平朝向角（MC yaw 原始度数，-180~180，0=+Z 南）。 */
    YAW("yaw"),
    /** 俯仰角（MC pitch 度数，-90~90）。 */
    PITCH("pitch"),
    /** 单位视线向量分量（由视角计算，与渲染一致）。 */
    DIR_X("direction.x"), DIR_Y("direction.y"), DIR_Z("direction.z"),
    /** 速度分量（block/tick）：客户端按相邻 tick 位置差分计算，首 tick 为 0。 */
    VEL_X("velocity.x"), VEL_Y("velocity.y"), VEL_Z("velocity.z"),
    /** 当前生命值（仅 LivingEntity，其他实体恒 0）。 */
    HP("hp"),
    /** 最大生命值（仅 LivingEntity，其他实体恒 0）。 */
    HP_MAX("maxHp"),
    /** 着地（0/1）。 */
    GROUND("ground"),
    /** 潜行按键按下（0/1，shift 输入位而非姿态）。 */
    SNEAKING("sneaking"),
    /** 着火（0/1）。 */
    ON_FIRE("onFire"),
    /** 游泳中（0/1）。 */
    SWIMMING("swimming"),
    /** 疾跑中（0/1）。 */
    SPRINTING("sprinting");

    /** 生成可直接内插进公式的属性路径。 */
    fun call(handle: String): String = "entity.$handle.$wire"

    companion object {
        private val BY_WIRE = entries.associateBy { it.wire }

        /** 按线上名反查；未知名返回 null。 */
        fun fromWire(wire: String): EntityProp? = BY_WIRE[wire]
    }
}

/**
 * 世界环境属性枚举：`world.<wire>` 的封闭词表，无需登记句柄。
 */
enum class WorldProp(val wire: String) {
    /** 主世界时钟当日刻（0~23999）。 */
    DAY_TIME("dayTime"),
    /** 主世界时钟总刻。 */
    GAME_TIME("gameTime"),
    /** 降雨强度（0~1，含平滑过渡）。 */
    RAIN("rain"),
    /** 雷暴强度（0~1，含平滑过渡）。 */
    THUNDER("thunder"),
    /** 月相序号 0~7，按主世界时钟推算（每 24000 刻推进一相）。 */
    MOON_PHASE("moonPhase");

    /** 生成可直接内插进公式的属性路径。 */
    fun call(): String = "world.$wire"

    companion object {
        private val BY_WIRE = entries.associateBy { it.wire }

        /** 按线上名反查；未知名返回 null。 */
        fun fromWire(wire: String): WorldProp? = BY_WIRE[wire]
    }
}
