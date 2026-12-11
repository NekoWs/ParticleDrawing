# Rings use a scoped radius. Color encodes the local parameter and ring index.
pdraw particle compose ctx_rings at 10 20 30 { life 20; repeat 20 as ring { let r = .2 * (ring.index + 1); draw curve polar(r, TAU * sample.u, .3 * sin(r - 2 * time.s)) render points max_gap .15 { look { color = rgb(sample.u, ring.index / 19, 1); alpha = .8; } }; } }
# Five turns per arm. The off-center distance shifts the vertical wave.
pdraw particle compose ctx_spiral at 10 20 30 { life 20; repeat 16 as arm { let r = .25 + 2.2 * sample.u; let a = TAU * (5 * sample.u + arm.index / 16); let x = r * cos(a); let z = r * sin(a); let d = hypot(x - 2.35, z - 1.35); draw curve vec3(x, .35 * sin(2 * d - 4 * time.s), z) render points max_gap .1 { look { color = rgb(sample.u, arm.index / 15, .7); alpha = .75; } }; } }
# Different Bezier control radii require one common refinement for all four strands.
pdraw particle compose ctx_ribbon at 10 20 30 { life 20; repeat 4 as wave { let r = .45 + .55 * wave.index; let lane = wave.index * 3; let h = .1 * sin(TAU * sample.u - 2 * time.s); draw curve math.bezier(vec3(0, 0, lane), vec3(.2, r + h, lane), vec3(2, -r + h, lane), vec3(3, 0, lane), sample.u) render ribbon max_gap .08 { look { color = rgb(sample.u, wave.index / 3, .6); alpha = .75; } }; } }
# Nested path placement and repeat indices survive filtering and flat-index remapping.
pdraw particle compose ctx_where at 10 20 30 { life 3; path circle plane xz radius (2); along path count 3 as mark { repeat 2 as row { let r = .1 * row.count + .6 * (mark.index + row.index) + .03 * mark.u; draw curve vec3(0, (r + time.s) * sample.u, row.index) where (sample.index > 1 && sample.index % 3 != 0 && i != 35) render points max_gap .04 { look { color = rgb(sample.u, mark.index / 2, row.index); alpha = (sample.count * 1024 + i) / 100000; } }; } } }
# reject
pdraw particle compose ctx_bad_gap at 10 20 30 { draw curve vec3(sample.u, 0, 0) render points max_gap 0; }
pdraw particle compose ctx_bad_sample at 10 20 30 { repeat 2 as row { let bad = row.index + sample.count; draw curve vec3(bad, 0, 0) render points max_gap .1; } }
pdraw particle compose ctx_overflow at 10 20 30 { draw dot render points samples 1048576; repeat 2 as row { draw curve vec3(row.index, sample.u, 0) render points max_gap .1; } }
pdraw particle compose ctx_bad_random at 10 20 30 { repeat 2 as row { draw curve vec3(rand(1), sample.u, row.index) render points max_gap .1; } }
pdraw particle compose ctx_bad_ordinal at 10 20 30 { repeat 2 as row { let n = sample.ordinal; draw curve vec3(n, sample.u, row.index) render points max_gap .1; } }
pdraw particle compose ctx_bad_index at 10 20 30 { repeat 2 as row { draw curve vec3(sample.index, sample.u, row.index) render points max_gap .1; } }
