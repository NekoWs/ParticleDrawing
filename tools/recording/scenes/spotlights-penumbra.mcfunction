# 临时测试世界。同一机位分别设 spotlightEmitterRadius 为 0 和 0.8，关闭空气光束观察投影。
gamemode spectator @s
tp @s 5.5 213.4 4.0 159 0
fill -11 208 -10 11 222 10 minecraft:gray_concrete hollow
fill -10 209 -10 10 221 -10 minecraft:smooth_stone
fill -10 209 -9 10 209 9 minecraft:polished_andesite
fill 0 210 -5 0 215 -5 minecraft:chiseled_stone_bricks
fill -3 210 -8 -3 215 -8 minecraft:stone_bricks
pdraw particle draw dot as warm at 0.5 216 -0.5 look light 15 light_only color #ffb572 spot 31,23,1.3 light_dir 180 -7 light_range 15.8 light_falloff smooth life 2400
