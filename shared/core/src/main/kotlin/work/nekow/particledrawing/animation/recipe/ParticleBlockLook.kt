package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.api.ParticleBloomMode
import work.nekow.particledrawing.animation.recipe.ParticleBlockReader.Token
import work.nekow.particledrawing.api.ParticleSceneMaterialField
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.api.ParticleStyle
import work.nekow.particledrawing.api.ParticleVisual

internal object ParticleBlockLook {
    private val sceneMaterialFields = ParticleSceneMaterialField.entries.associateBy { it.key }
    val staticFields = setOf("texture", "style", "glow", "size", "bloom") + sceneMaterialFields.keys
    val dynamicFields = setOf("color", "alpha", "scale")
    private val styles = ParticleStyle.entries.mapTo(hashSetOf()) { it.name.lowercase() }
    private val decimal = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")

    fun visual(fields: Map<String, String>): ParticleVisual = ParticleVisual().apply {
        fields["style"]?.let { value -> style(ParticleStyle.entries.first { it.name.equals(value, ignoreCase = true) }) }
        fields["texture"]?.let(::texture)
        fields["size"]?.toFloat()?.let { anisoWorld(it, it) }
        fields["glow"]?.let {
            additive(it == "additive")
            glowing(it != "none")
        }
        fields["additive"]?.let { additive(it.toBooleanStrict()) }
        if ("bloom" in fields || fields.keys.any(sceneMaterialFields::containsKey)) {
            sceneMaterial = ParticleSceneMaterial(
                fields["depth_fade"]?.toFloat() ?: 0f,
                fields["distortion"]?.toFloat() ?: 0f,
                fields["dispersion"]?.toFloat() ?: 0f,
                fields["refraction_tint"]?.toFloat() ?: 0f,
                fields["emission"]?.toFloat() ?: 0f,
                fields["bloom"]?.let(ParticleBloomMode::fromKey) ?: ParticleBloomMode.AUTO,
            )
        }
    }

    fun read(
        input: ParticleBlockReader, field: String, suggest: ((Int, Collection<String>) -> Unit)?,
    ): String = with(input) {
        val material = sceneMaterialFields[field]
        val numeric = material != null || field == "size"
        val start = nextOffset()
        if (field == "bloom") suggest?.invoke(start, ParticleBloomMode.keys)
        val value = if (field == "texture" && peek().startsWith('"')) value()
            else word(if (numeric) Token.NUMBER else Token.VALUE)
        if (field == "bloom" && value !in ParticleBloomMode.keys) failLocalized("error.visual.bloom", start)
        if (field == "glow" && value !in setOf("additive", "normal", "none")) failLocalized("error.block.glow_mode", start)
        if (field == "additive" && value.toBooleanStrictOrNull() == null) fail("expected true or false for 'additive'", start)
        if (value.isEmpty() || value in setOf("}", "{", "(", ")", "=", ",")) fail("expected value for '$field'", start)
        if (material != null) {
            val amount = value.takeIf(decimal::matches)?.toDoubleOrNull()
            if (amount == null || amount !in 0.0..material.max.toDouble()) {
                fail("'$field' must be in 0..${material.max}", start)
            }
        } else if (numeric && (!decimal.matches(value) || value.toFloatOrNull()?.isFinite() != true)) {
            fail("expected numeric $field", start)
        }
        if (field == "style" && value !in styles) fail("unknown particle style '$value'", start)
        value
    }
}
