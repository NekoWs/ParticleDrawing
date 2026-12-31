# 仅用于临时测试世界。启用 showSpotlightBeams 及 maxShadowedParticleLights = 4。
gamemode spectator @s
tp @s 0.5 213.8 9.0 180 9
fill -11 209 -10 11 222 12 minecraft:gray_concrete hollow
fill -10 209 -9 10 209 11 minecraft:smooth_stone
fill -9 209 -8 9 209 7 minecraft:polished_andesite
fill -8 209 -7 8 209 -1 minecraft:light_gray_wool
fill -8 209 0 8 209 3 minecraft:light_gray_concrete
fill -1 209 -8 1 209 7 minecraft:polished_diorite
fill -10 210 -10 10 220 -10 minecraft:light_gray_concrete
fill -10 210 -10 10 211 -10 minecraft:polished_andesite
fill -9 212 -10 9 217 -10 minecraft:smooth_stone
fill -1 212 -10 1 217 -10 minecraft:polished_diorite
fill -10 218 -10 10 218 -10 minecraft:polished_andesite
fill -4 210 -4 -4 215 -4 minecraft:polished_andesite
fill -4 210 -4 -4 210 -4 minecraft:chiseled_stone_bricks
fill -4 215 -4 -4 215 -4 minecraft:chiseled_stone_bricks
fill 4 210 -9 7 210 -7 minecraft:smooth_stone
fill 4 211 -9 7 211 -8 minecraft:stone_bricks
pdraw particle draw dot as warm at -5.0 218.5 -0.5 look light 15 light_only color #ff9646 spot 25,13,1.3 light_dir -165 -54 light_range 15.8 light_falloff smooth life 2400
pdraw particle draw dot as cool at 5.5 218.5 -0.5 look light 15 light_only color #66c2ff spot 23,12,1.2 light_dir 170 -43 light_range 15.8 light_falloff smooth life 2400
pdraw particle draw dot as warmBulb at -5.0 218.5 -0.5 look glow color #ffca8a size_world 0.15 0.15 life 2400
pdraw particle draw dot as coolBulb at 5.5 218.5 -0.5 look glow color #b4ebff size_world 0.15 0.15 life 2400
