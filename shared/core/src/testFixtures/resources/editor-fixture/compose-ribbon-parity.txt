pdraw camera look 0 128 14 0 128 0 45 0

# Dark bends in front of identical emissive cores, with an uncovered reference in the middle.
pdraw particle compose ribbon_dark_99 at -3.2 130.25 0 { look { glow normal; } draw curve vec3(4 * (sample.u - 0.5), 0.75 - 3 * abs(sample.u - 0.5), 0) render ribbon samples 3 { look { color = rgb(0.1,0.1,0.1); alpha = 0.99; size 0.8; } } draw dot offset local.z (-1) render points samples 1 { look { color = rgb(0.68,0.08,0.02); size 3.2; glow additive; emission 1; } } life 200; burst instanced; }
pdraw particle compose ribbon_dark_half at 3.2 130.25 0 { draw curve vec3(4 * (sample.u - 0.5), 0.75 - 3 * abs(sample.u - 0.5), 0) render ribbon samples 3 { look { color = rgb(0.1,0.1,0.1); alpha = 0.5; size 0.8; glow normal; } } draw dot offset local.z (-1) render points samples 1 { look { color = rgb(0.68,0.08,0.02); size 3.2; glow additive; emission 1; } } life 200; }
pdraw particle compose ribbon_clear_reference at 0.0 130.25 -1 { draw dot render points samples 1 { look { color = rgb(0.68,0.08,0.02); size 3.2; glow additive; emission 1; } } life 200; }

# Compare the emissive bend with the same ribbon drawn without emission.
pdraw particle compose ribbon_emission at -3.2 127.25 0 { draw curve vec3(4 * (sample.u - 0.5), 0.75 - 3 * abs(sample.u - 0.5), 0) render ribbon samples 3 { look { color = rgb(0.25,0.5,0.75); size 0.65; glow normal; emission 0.5; } } life 200; }
pdraw particle compose ribbon_emission_reference at 3.2 127.25 0 { draw curve vec3(4 * (sample.u - 0.5), 0.75 - 3 * abs(sample.u - 0.5), 0) render ribbon samples 3 { look { color = rgb(0.25,0.5,0.75); size 0.65; glow normal; } } life 200; }

# Explicit instancing still applies to the additive draw. Omission still defaults to additive.
pdraw particle compose ribbon_mixed at -5.4 125 0 { look { glow normal; color = rgb(0.2,0.65,0.4); size 0.45; } draw line from -1 0 0 to 1 0 0 render ribbon samples 3; draw line from 2.6 0 0 to 4.6 0 0 render ribbon samples 3 { look { glow additive; } } draw line from 6.2 0 0 to 8.2 0 0 render ribbon samples 3 { look { glow none; } } life 200; burst instanced; }
pdraw particle compose ribbon_default at 5.4 125 0 { look { color = rgb(0.2,0.65,0.4); size 0.45; } draw line from -1 0 0 to 1 0 0 render ribbon samples 3; life 200; }
