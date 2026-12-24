advancement revoke @s only karczmy:sleep
execute at @s if block ~ ~ ~ minecraft:red_bed if entity @s[nbt={Inventory:[{tag:{kk_room:"red"}}]}] run function karczmy:rest_red
execute at @s if block ~ ~ ~ minecraft:green_bed if entity @s[nbt={Inventory:[{tag:{kk_room:"green"}}]}] run function karczmy:rest_green
execute at @s if block ~ ~ ~ minecraft:blue_bed if entity @s[nbt={Inventory:[{tag:{kk_room:"blue"}}]}] run function karczmy:rest_blue
execute at @s if block ~ ~ ~ minecraft:yellow_bed if entity @s[nbt={Inventory:[{tag:{kk_room:"yellow"}}]}] run function karczmy:rest_yellow
execute at @s if block ~ ~ ~ minecraft:orange_bed if entity @s[nbt={Inventory:[{tag:{kk_room:"orange"}}]}] run function karczmy:rest_orange
execute at @s if block ~ ~ ~ minecraft:brown_bed if entity @s[nbt={Inventory:[{tag:{kk_room:"brown"}}]}] run function karczmy:rest_brown
