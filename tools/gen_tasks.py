"""
Generates src/main/resources/assets/mimic/tasks.json -- exactly 1000 tasks.

Every task has a structured high-level `cmd` (what a future agent would be told) next to the
human-readable title/desc (what you're told). Re-run after editing:  python tools/gen_tasks.py
"""
import json
import os
from collections import OrderedDict

TARGET = 1000
cats = OrderedDict()


def add(cat, title, desc, cmd, diff=2, tags=()):
    cats.setdefault(cat, [])
    if any(t["title"] == title for t in cats[cat]):
        return
    cats[cat].append({"cat": cat, "title": title, "desc": desc, "cmd": cmd, "diff": diff, "tags": list(tags)})


def nice(i):
    return i.split(":")[-1].replace("_", " ")


# ------------------------------------------------------------------ movement
DIRS = [("north", "dz=-{n}"), ("south", "dz={n}"), ("east", "dx={n}"), ("west", "dx=-{n}")]
for mode, how, d in [("Walk", "walking (no sprint)", 1), ("Sprint", "sprinting the whole way", 1), ("Sneak", "sneaking the whole way", 2)]:
    for n in (20, 50, 100, 200):
        if mode == "Sneak" and n > 50:
            continue
        for dname, rel in DIRS:
            add("movement", f"{mode} {n} blocks {dname}",
                f"Travel {n} blocks {dname} from where you stand, {how}. Go around or over whatever terrain is in the way like you normally would.",
                f"goto rel {rel.format(n=n)} mode={mode.lower()}", d + (n >= 100), ["travel", mode.lower(), dname])
for n in (5, 10, 20, 40):
    add("movement", f"Pillar up {n} blocks", f"Jump-place blocks under yourself to rise {n} blocks straight up, then get back down safely.",
        f"pillar up={n}", 2, ["pillar", "blocks"])
    add("movement", f"Bridge {n} blocks over a gap", f"Find (or make) a gap/void/water and build a 1-wide bridge {n} blocks long across it, sneak-bridging backwards.",
        f"bridge length={n}", 2 + (n >= 20), ["bridge", "blocks"])
    add("movement", f"Dig straight down {n} blocks safely", f"Dig down {n} blocks using a 1x2 staircase-safe method (never dig the block you stand on directly into the unknown).",
        f"descend depth={n} safe=true", 2, ["dig", "descend"])
for n in (10, 25, 50):
    add("movement", f"Swim {n} blocks across water", f"Find a lake, river or ocean and swim {n} blocks through it (surface or underwater, your choice).",
        f"swim distance={n}", 2, ["swim", "water"])
for y in (90, 120, 150):
    add("movement", f"Climb terrain to y={y}", f"Climb hills/mountains (no pillaring) until you are standing at y={y} or higher.",
        f"goto y>={y} pillar=false", 3, ["climb", "mountain"])
for t in [
    ("Jump across a 1-block gap", "Find or dig a 1-block wide gap and jump across it.", "parkour gap=1", 1),
    ("Sprint-jump across a 2-block gap", "Find or dig a 2-block gap and sprint-jump across it.", "parkour gap=2", 2),
    ("Sprint-jump across a 3-block gap", "Dig or build a 3-block gap and make the sprint jump.", "parkour gap=3", 3),
    ("Climb a ladder 10 blocks", "Place (or find) a ladder column at least 10 tall and climb it, then climb back down.", "climb ladder height=10", 2),
    ("Climb scaffolding 10 blocks", "Place scaffolding 10 high, climb up, then come down by sneaking.", "climb scaffolding height=10", 2),
    ("Climb vines 8 blocks", "Find vines in a jungle/swamp (or place them) and climb at least 8 blocks.", "climb vines height=8", 3),
    ("Jump up a 1-block staircase of 10 steps", "Build or find a 1-step staircase of 10 blocks and jump up it without stopping.", "climb steps=10", 1),
    ("Walk along a 1-wide ledge for 15 blocks", "Build or find a 1-wide path with a drop on both sides and walk it end to end without falling.", "walk ledge length=15", 2),
    ("Sneak along a cliff edge", "Sneak along the edge of a cliff or tall build for at least 20 blocks without falling.", "walk edge length=20 sneak=true", 2),
    ("Drop down a 20-block fall into water", "Find a spot where you can fall 20+ blocks into water at least 2 deep, and jump.", "fall height=20 into=water", 2),
    ("Water-bucket clutch", "Jump from 20+ blocks and place a water bucket just before landing to survive.", "clutch item=water_bucket height>=20", 4),
    ("Get out of a 2-deep hole without blocks", "Dig a 2-deep, 1x1 hole, stand in it, then get out without placing blocks.", "escape hole depth=2 blocks=false", 2),
    ("Escape a 1x1 hole 5 deep", "Dig a 5-deep 1x1 pit, drop in, and get out any way you can.", "escape hole depth=5", 2),
    ("Run in a big circle", "Sprint in a large circle (about 10 block radius) for one full lap, looking ahead.", "path circle r=10 mode=sprint", 1),
    ("Walk a square path", "Walk a 15x15 square path back to your start point, turning at each corner.", "path square size=15", 1),
    ("Zig-zag sprint through a forest", "Sprint 60 blocks through a dense forest, weaving between trees without stopping.", "goto rel distance=60 terrain=forest mode=sprint", 2),
    ("Cross a river by boat", "Craft or find a boat, cross a river or lake, and get back out on the far side.", "boat cross water", 2),
    ("Row a boat 100 blocks", "Place a boat on water and row it at least 100 blocks.", "boat travel distance=100", 2),
    ("Ride a minecart 50 blocks", "Find or build a rail line and ride a minecart along at least 50 blocks of it.", "minecart ride distance=50", 3),
    ("Ride a horse 100 blocks", "Mount a tamed horse with a saddle and ride it at least 100 blocks.", "ride entity=horse distance=100", 3),
    ("Ride a pig with a carrot on a stick", "Saddle a pig, steer it with a carrot on a stick for 20+ blocks.", "ride entity=pig distance=20", 4),
    ("Walk backwards 20 blocks", "Walk 20 blocks while facing the opposite direction (holding S).", "goto rel distance=20 facing=back", 1),
    ("Strafe around a tree", "Circle-strafe around a tree trunk 3 times while keeping your crosshair on it.", "strafe around=tree laps=3", 2),
    ("Crawl through a 1-block gap", "Build a 1-high tunnel and crawl through it (trapdoor trick or swimming).", "crawl length=5", 3),
    ("Sprint-jump down a hill", "Find a hill and sprint-jump all the way down it as fast as possible.", "descend terrain=hill mode=sprint_jump", 1),
    ("Navigate through a dark cave 50 blocks", "Enter a cave and go at least 50 blocks in, using torches to see.", "explore cave distance=50", 3),
    ("Climb out of a ravine", "Find a ravine, get to the bottom, and climb back out without pillaring.", "escape ravine pillar=false", 3),
    ("Swim up a waterfall/bubble column", "Swim up a waterfall or soul-sand bubble column at least 10 blocks.", "swim up height=10", 3),
    ("Use soul sand bubble column to dive", "Make a magma bubble column and ride it downward.", "bubble_column direction=down", 4),
    ("Sprint and stop on a target block", "Place a gold block 30 blocks away, sprint to it and stop exactly on top of it.", "goto block=gold_block precise=true", 2),
    ("Move through lava-adjacent terrain safely", "Find surface/underground lava and walk past it within 2 blocks without touching it.", "pass hazard=lava margin=2", 3),
    ("Walk on ice and stop on a block", "Find or place ice and sprint-slide, then stop on a chosen block.", "goto terrain=ice precise=true", 2),
    ("Jump onto a slime block and bounce", "Place a slime block, jump on it from 5+ blocks up, and bounce 3 times.", "bounce block=slime_block times=3", 3),
    ("Use a ladder to climb out of a pit", "Dig a 6-deep pit, place ladders and climb out.", "escape pit depth=6 using=ladder", 2),
    ("Follow a river downstream 100 blocks", "Walk or swim alongside a river, following its direction for 100 blocks.", "follow terrain=river distance=100", 2),
    ("Elytra glide from a tower", "With an elytra equipped, jump off a 30+ block tower and glide as far as you can.", "elytra glide from_height=30", 4),
    ("Elytra flight with rockets", "Fly with elytra and firework rockets for at least 300 blocks and land safely.", "elytra fly distance=300", 5),
    ("Jump on top of a 1-high fence-gate gap", "Build a fence and get past it using a gate (open, walk through, close).", "pass obstacle=fence via=gate", 1),
    ("Open and walk through 5 doors", "Build or find a line of doors and walk through 5 of them, opening and closing each.", "pass obstacle=door count=5", 1),
    ("Get on top of a 2-block wall", "Find a 2-high wall and get over it without breaking it.", "pass obstacle=wall height=2", 2),
]:
    add("movement", t[0], t[1], t[2], t[3], ["movement"])

# ------------------------------------------------------------------ navigation / exploration
BIOMES = ["plains", "forest", "birch_forest", "dark_forest", "taiga", "snowy_plains", "desert", "savanna", "jungle", "swamp",
          "mangrove_swamp", "badlands", "meadow", "cherry_grove", "beach", "ocean", "river", "mushroom_fields",
          "flower_forest", "sunflower_plains", "stony_peaks", "snowy_slopes", "lush_caves", "dripstone_caves", "pale_garden"]
for b in BIOMES:
    add("navigation", f"Find a {nice(b)} biome", f"Travel until you are standing in a {nice(b)} biome (check with F3 if unsure). Then stop.",
        f"find biome=minecraft:{b}", 3, ["biome", "explore"])
STRUCTS = [("village", 3), ("ruined portal", 3), ("shipwreck", 4), ("desert pyramid", 4), ("jungle temple", 4),
           ("pillager outpost", 4), ("igloo", 4), ("witch hut", 4), ("ocean ruin", 4), ("trail ruins", 5),
           ("mineshaft", 4), ("dungeon (spawner room)", 4), ("geode", 3), ("ravine", 2), ("lava lake", 2),
           ("woodland mansion", 5), ("ocean monument", 5), ("ancient city", 5), ("stronghold", 5), ("trial chamber", 4)]
for s, d in STRUCTS:
    add("navigation", f"Find a {s}", f"Explore until you find a {s}. Walk up to it / into it so it's clearly on screen.",
        f"find structure={s.replace(' ', '_').split('(')[0].strip('_')}", d, ["structure", "explore"])
for n in (100, 250, 500):
    for dname, rel in DIRS:
        add("navigation", f"Travel {n} blocks {dname} using F3 coordinates", f"Note your F3 coordinates and travel exactly {n} blocks {dname} (within 3 blocks), using F3 to check.",
            f"goto rel {rel.format(n=n)} precise=3", 2 + (n >= 500), ["coordinates", dname])
for t in [
    ("Go to exact coordinates someone typed in chat", "Type a random coordinate 150 blocks away in chat for yourself, then go there.", "goto abs from=chat"),
    ("Return to world spawn", "Find your way back to world spawn (use a compass or memory).", "goto spawn"),
    ("Return to your bed", "Go back to where your bed is placed.", "goto bed"),
    ("Navigate home after getting lost", "Wander off 200+ blocks in random directions, then find your way back home without /tp.", "goto home after=wander"),
    ("Use a compass to find spawn", "Craft or hold a compass and follow it back to spawn.", "goto spawn using=compass"),
    ("Explore and map an area", "Craft a map, open it and walk until the whole map is filled in.", "explore fill=map"),
    ("Mark a spot with a tall pillar", "Build a 15-block-tall dirt/cobble pillar as a landmark at a spot, then walk 100 blocks away and back to it.", "landmark build_and_return=100"),
    ("Climb the highest point nearby", "Look around for the highest terrain you can see and climb to its top.", "goto highest_visible"),
    ("Find a cave entrance", "Explore the surface until you find a cave opening big enough to walk into.", "find cave_entrance"),
    ("Find a surface lava pool", "Find exposed lava on the surface.", "find block=minecraft:lava surface=true"),
    ("Find sugar cane", "Find sugar cane growing next to water.", "find block=minecraft:sugar_cane"),
    ("Find a pumpkin patch", "Find naturally growing pumpkins.", "find block=minecraft:pumpkin"),
    ("Find a bee nest", "Find a bee nest on a tree.", "find block=minecraft:bee_nest"),
    ("Find exposed iron ore from the surface", "Look along cliffs/caves for iron ore you can see without digging.", "find block=minecraft:iron_ore exposed=true"),
    ("Find exposed diamonds in a cave", "Cave-explore until you see diamond ore.", "find block=minecraft:diamond_ore exposed=true"),
    ("Find an ender pearl-dropping enderman", "Find an enderman at night or in a warped forest.", "find entity=minecraft:enderman"),
    ("Find and follow a trail of torches you placed", "Place torches every 10 blocks walking out 100 blocks, then follow them home.", "trail torches out=100 back=true"),
    ("Locate a structure with /locate and travel there", "Use /locate structure to find one, then go there on foot.", "locate_and_go structure=any"),
    ("Explore a cave system for 5 minutes", "Spend about 5 minutes exploring caves, lighting your way and collecting what you find.", "explore cave minutes=5"),
    ("Walk to the edge of the render distance and back", "Pick a distant visible landmark at the edge of what you can see, go there, and return.", "goto visible_landmark return=true"),
]:
    add("navigation", t[0], t[1], t[2], 3, ["navigation"])

# ------------------------------------------------------------------ mining
ORES = [("coal_ore", (8, 16, 32)), ("iron_ore", (3, 8, 16)), ("copper_ore", (8, 24)), ("gold_ore", (3, 8)),
        ("redstone_ore", (4, 12)), ("lapis_ore", (3, 8)), ("diamond_ore", (1, 4)), ("emerald_ore", (1,)),
        ("deepslate_iron_ore", (4, 12)), ("deepslate_diamond_ore", (1, 3)), ("deepslate_gold_ore", (3,)),
        ("deepslate_redstone_ore", (6,)), ("nether_quartz_ore", (8, 24)), ("nether_gold_ore", (6,)), ("ancient_debris", (1, 4))]
for ore, counts in ORES:
    for n in counts:
        d = 2 + (ore in ("diamond_ore", "deepslate_diamond_ore", "emerald_ore", "ancient_debris")) * 2 + (n > 10)
        add("mining", f"Mine {n} {nice(ore)}", f"Find and mine {n} {nice(ore)} with a suitable pickaxe. Collect the drops.",
            f"mine block=minecraft:{ore} count={n}", min(d, 5), ["ore", ore])
BLOCKS = [("stone", (16, 64)), ("cobblestone", (32,)), ("dirt", (16, 64)), ("sand", (16, 64)), ("gravel", (16,)),
          ("clay", (8, 16)), ("granite", (16,)), ("diorite", (16,)), ("andesite", (16,)), ("deepslate", (32,)),
          ("tuff", (16,)), ("calcite", (8,)), ("obsidian", (4, 10)), ("netherrack", (64,)), ("basalt", (16,)),
          ("blackstone", (16,)), ("glowstone", (8,)), ("ice", (8,)), ("packed_ice", (8,)), ("snow_block", (8,)),
          ("terracotta", (16,)), ("red_sand", (16,)), ("sandstone", (16,)), ("mud", (8,)), ("moss_block", (8,)),
          ("amethyst_cluster", (4,)), ("pointed_dripstone", (6,)), ("end_stone", (32,)), ("soul_sand", (16,)), ("magma_block", (4,))]
for b, counts in BLOCKS:
    for n in counts:
        add("mining", f"Mine {n} {nice(b)}", f"Break and collect {n} {nice(b)} using the right tool.",
            f"mine block=minecraft:{b} count={n}", 1 + (n >= 64) + (b in ("obsidian", "ancient_debris", "end_stone", "glowstone")), ["block", b])
for y in (40, 16, 0, -32, -58):
    add("mining", f"Staircase down to y={y}", f"From the surface, dig a walkable 1-wide staircase down to y={y}.",
        f"staircase to_y={y}", 2 + (y < 0), ["staircase", "dig"])
for L in (16, 32, 64):
    for y in (11, -54):
        add("mining", f"Dig a {L}-block 1x2 tunnel at y={y}", f"Go to y={y} and dig a straight 1x2 tunnel {L} blocks long, mining any ores you uncover.",
            f"tunnel length={L} y={y} size=1x2", 2 + (L >= 64), ["tunnel", "strip"])
for t in [
    ("Branch mine with 4 branches", "Dig a main tunnel with 4 side branches, each 10 long, spaced 3 apart.", "branch_mine branches=4 len=10 spacing=3", 3),
    ("Clear a 5x5x3 room underground", "Hollow out a 5x5 area 3 high underground.", "excavate size=5x5x3", 2),
    ("Clear a 10x10x4 room underground", "Hollow out a 10x10x4 room underground.", "excavate size=10x10x4", 4),
    ("Flatten a 10x10 area of terrain", "Make a 10x10 patch of ground perfectly flat by digging and filling.", "flatten size=10x10", 3),
    ("Dig a 3x3 shaft down 15 blocks", "Dig a 3x3 vertical shaft 15 blocks deep (leave a way to get out).", "excavate shaft=3x3 depth=15", 3),
    ("Mine out an entire ore vein", "Find any ore vein and mine every block of it, following it through stone.", "mine vein=any complete=true", 2),
    ("Mine a geode's amethyst", "Find a geode, break in and collect amethyst shards.", "mine block=minecraft:amethyst_cluster in=geode", 4),
    ("Break a mob spawner", "Find a dungeon spawner and break it (with torches up to prevent spawns).", "break block=minecraft:spawner", 4),
    ("Mine with Efficiency/Fortune swap", "Use a Silk Touch or Fortune pickaxe on ores, swapping tools as appropriate.", "mine tool_swap=true", 4),
    ("Mine around lava safely", "Mine a vein next to lava without getting burned (block the lava off first).", "mine hazard=lava safe=true", 4),
    ("Collect obsidian with water + lava", "Make obsidian by pouring water onto a lava source and mine it.", "make block=minecraft:obsidian method=water_lava", 3),
    ("Mine 20 blocks only with a wooden pickaxe", "Mine 20 stone using only a wooden pickaxe, then let it break.", "mine block=minecraft:stone count=20 tool=wooden_pickaxe", 1),
    ("Dig out a hillside into a cave home", "Carve a 5x5 room into the side of a hill.", "excavate hillside=5x5x3", 3),
    ("Tunnel through a mountain", "Dig a tunnel straight through a hill/mountain from one side to the other.", "tunnel through=hill", 3),
    ("Mine sand down to sandstone", "Dig through a desert's sand until you reach sandstone, collecting everything.", "dig through=sand until=sandstone", 2),
]:
    add("mining", t[0], t[1], t[2], t[3], ["mining"])

# ------------------------------------------------------------------ gathering
WOODS = ["oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak"]
for w in WOODS:
    for n in (4, 16, 32):
        add("gathering", f"Chop {n} {nice(w)} logs", f"Find {nice(w)} trees and chop {n} logs. Replant a sapling if you get one.",
            f"gather item=minecraft:{w}_log count={n}", 1 + (n >= 32) + (w in ("mangrove", "cherry", "pale_oak", "jungle")), ["wood", w])
    add("gathering", f"Clear an entire {nice(w)} tree", f"Chop a whole {nice(w)} tree including the top logs, and clean up floating leaves.",
        f"fell tree=minecraft:{w} complete=true", 2, ["wood", w])
for item, n, how, d in [
    ("sugar_cane", 16, "Break sugar cane above the bottom block so it regrows.", 1),
    ("bamboo", 32, "Collect bamboo in a jungle.", 2), ("kelp", 16, "Swim down and harvest kelp.", 2),
    ("sweet_berries", 16, "Pick sweet berries from bushes in a taiga without getting hurt too much.", 2),
    ("brown_mushroom", 4, "Find brown mushrooms in dark places.", 2), ("red_mushroom", 4, "Find red mushrooms in dark places.", 2),
    ("cactus", 8, "Harvest cactus in a desert.", 2), ("pumpkin", 4, "Harvest pumpkins.", 2), ("melon_slice", 16, "Break melons for slices.", 2),
    ("white_wool", 8, "Shear (or kill) sheep for wool.", 2), ("feather", 8, "Collect feathers from chickens.", 2),
    ("leather", 8, "Collect leather from cows.", 2), ("string", 8, "Collect string from spiders or cobwebs.", 3),
    ("bone", 8, "Collect bones from skeletons.", 3), ("gunpowder", 4, "Collect gunpowder from creepers.", 3),
    ("ender_pearl", 2, "Collect ender pearls from endermen.", 4), ("slime_ball", 4, "Collect slime balls.", 4),
    ("honeycomb", 3, "Shear a bee nest/hive with a campfire underneath.", 3), ("honey_bottle", 2, "Use bottles on a full bee nest with a campfire underneath.", 3),
    ("apple", 3, "Get apples from oak/dark oak leaves.", 2), ("flint", 4, "Break gravel until you get flint.", 1),
    ("clay_ball", 16, "Mine clay for clay balls.", 2), ("snowball", 16, "Collect snowballs with a shovel.", 1),
    ("ink_sac", 4, "Hunt squid for ink sacs.", 3), ("glow_ink_sac", 2, "Hunt glow squid.", 4),
    ("cocoa_beans", 4, "Harvest cocoa from jungle trees.", 3), ("glow_berries", 4, "Harvest glow berries in lush caves.", 3),
    ("seagrass", 8, "Shear seagrass underwater.", 2), ("lily_pad", 4, "Collect lily pads in a swamp.", 2), ("vine", 8, "Shear vines.", 2),
    ("dandelion", 4, "Pick dandelions.", 1), ("poppy", 4, "Pick poppies.", 1), ("cornflower", 2, "Pick cornflowers.", 2),
    ("blue_orchid", 2, "Find blue orchids in a swamp.", 3), ("sunflower", 2, "Pick sunflowers.", 3),
    ("wheat_seeds", 16, "Break grass for seeds.", 1), ("egg", 4, "Collect eggs from chickens.", 2), ("rabbit_hide", 2, "Hunt rabbits.", 3),
    ("prismarine_shard", 4, "Collect prismarine shards near a monument.", 5), ("nautilus_shell", 1, "Find a nautilus shell (fishing/drowned).", 5),
    ("turtle_scute", 1, "Get a turtle scute by raising a baby turtle.", 5), ("pointed_dripstone", 4, "Collect pointed dripstone.", 3),
    ("glow_lichen", 4, "Shear glow lichen in caves.", 2), ("moss_block", 8, "Collect moss from lush caves.", 3),
]:
    add("gathering", f"Collect {n} {nice(item)}", how + f" Get {n} total.", f"gather item=minecraft:{item} count={n}", d, ["gather", item])
for n in (3, 8):
    add("gathering", f"Catch {n} fish", f"Craft or use a fishing rod and catch {n} fish.", f"fish count={n}", 2 + (n > 3), ["fishing"])

# ------------------------------------------------------------------ crafting
CRAFT = [
    # (item, count, difficulty)
    ("crafting_table", 1, 1), ("oak_planks", 16, 1), ("stick", 8, 1), ("chest", 1, 1), ("barrel", 1, 2), ("furnace", 1, 1),
    ("torch", 16, 1), ("ladder", 6, 1), ("oak_door", 3, 1), ("oak_trapdoor", 2, 1), ("oak_fence", 6, 1), ("oak_fence_gate", 1, 1),
    ("oak_stairs", 8, 1), ("oak_slab", 6, 1), ("oak_sign", 3, 1), ("oak_boat", 1, 1), ("bowl", 4, 1), ("white_bed", 1, 2),
    ("wooden_pickaxe", 1, 1), ("wooden_axe", 1, 1), ("wooden_sword", 1, 1), ("wooden_shovel", 1, 1), ("wooden_hoe", 1, 1),
    ("stone_pickaxe", 1, 1), ("stone_axe", 1, 1), ("stone_sword", 1, 1), ("stone_shovel", 1, 1), ("stone_hoe", 1, 1),
    ("iron_pickaxe", 1, 2), ("iron_axe", 1, 2), ("iron_sword", 1, 2), ("iron_shovel", 1, 2), ("iron_hoe", 1, 2),
    ("diamond_pickaxe", 1, 4), ("diamond_sword", 1, 4), ("diamond_axe", 1, 4),
    ("leather_helmet", 1, 2), ("leather_chestplate", 1, 2), ("iron_helmet", 1, 2), ("iron_chestplate", 1, 3),
    ("iron_leggings", 1, 3), ("iron_boots", 1, 2), ("diamond_helmet", 1, 4), ("diamond_chestplate", 1, 5), ("shield", 1, 2),
    ("bow", 1, 2), ("arrow", 16, 2), ("crossbow", 1, 3), ("fishing_rod", 1, 2), ("shears", 1, 2), ("flint_and_steel", 1, 2),
    ("bucket", 1, 2), ("compass", 1, 3), ("clock", 1, 3), ("map", 1, 3), ("spyglass", 1, 3), ("lead", 1, 3), ("name_tag", 1, 5),
    ("bread", 4, 2), ("cake", 1, 3), ("cookie", 8, 2), ("pumpkin_pie", 2, 3), ("mushroom_stew", 1, 2), ("golden_apple", 1, 4),
    ("golden_carrot", 4, 3), ("beetroot_soup", 1, 2), ("rabbit_stew", 1, 4),
    ("stone_bricks", 16, 2), ("stone_brick_stairs", 8, 2), ("cobblestone_wall", 6, 1), ("cobblestone_stairs", 8, 1),
    ("bricks", 4, 3), ("glass_pane", 16, 2), ("white_wool", 2, 2), ("white_carpet", 6, 2), ("bookshelf", 1, 3), ("book", 3, 2),
    ("paper", 9, 2), ("painting", 1, 2), ("item_frame", 2, 2), ("flower_pot", 2, 2), ("lantern", 2, 2), ("campfire", 1, 2),
    ("smoker", 1, 2), ("blast_furnace", 1, 3), ("smithing_table", 1, 2), ("stonecutter", 1, 2), ("grindstone", 1, 2),
    ("loom", 1, 2), ("cartography_table", 1, 2), ("fletching_table", 1, 2), ("composter", 1, 1), ("anvil", 1, 4),
    ("enchanting_table", 1, 5), ("brewing_stand", 1, 4), ("cauldron", 1, 3), ("hopper", 1, 3), ("dropper", 1, 2),
    ("dispenser", 1, 3), ("observer", 1, 3), ("piston", 1, 3), ("sticky_piston", 1, 4), ("lever", 2, 1),
    ("stone_button", 2, 1), ("stone_pressure_plate", 2, 1), ("redstone_torch", 4, 2), ("repeater", 2, 3), ("comparator", 1, 4),
    ("redstone_lamp", 1, 3), ("note_block", 1, 3), ("jukebox", 1, 4), ("daylight_detector", 1, 4), ("tripwire_hook", 2, 2),
    ("target", 1, 3), ("rail", 16, 3), ("powered_rail", 6, 4), ("minecart", 1, 2), ("chest_minecart", 1, 3),
    ("tnt", 1, 3), ("iron_bars", 16, 2), ("iron_door", 1, 2), ("iron_trapdoor", 1, 2), ("chain", 2, 2), ("anvil", 1, 4),
    ("white_banner", 1, 3), ("armor_stand", 1, 2), ("scaffolding", 6, 3), ("beehive", 1, 3), ("lectern", 1, 3),
    ("respawn_anchor", 1, 5), ("lodestone", 1, 5), ("ender_chest", 1, 5), ("eye_of_ender", 1, 5), ("glass_bottle", 3, 2),
    ("sugar", 4, 1), ("bone_meal", 9, 1), ("white_dye", 2, 1), ("red_dye", 2, 1), ("yellow_dye", 2, 1), ("blue_dye", 1, 2),
    ("white_concrete_powder", 8, 3), ("white_stained_glass", 8, 3), ("candle", 1, 3), ("copper_block", 1, 2),
    ("cut_copper", 4, 3), ("lightning_rod", 1, 3), ("mud_bricks", 4, 3), ("polished_andesite", 4, 2), ("polished_deepslate", 4, 3),
    ("sandstone", 4, 1), ("smooth_stone", 4, 2), ("chiseled_stone_bricks", 1, 3), ("mossy_cobblestone", 4, 2),
    ("soul_torch", 4, 3), ("soul_lantern", 1, 3), ("crafter", 1, 4), ("decorated_pot", 1, 3), ("brush", 1, 3),
    ("wolf_armor", 1, 4), ("mace", 1, 5), ("bundle", 1, 3), ("recovery_compass", 1, 5), ("writable_book", 1, 3),
    ("firework_rocket", 3, 3), ("fire_charge", 2, 4), ("hay_block", 1, 2), ("dried_kelp_block", 1, 3), ("slime_block", 1, 4),
    ("honey_block", 1, 4), ("leather", 1, 3), ("snow_block", 2, 1), ("packed_mud", 2, 2), ("bamboo_planks", 4, 2),
]
seen = set()
for item, n, d in CRAFT:
    if item in seen:
        continue
    seen.add(item)
    add("crafting", f"Craft {n} {nice(item)}" if n > 1 else f"Craft {'an' if nice(item)[0] in 'aeiou' else 'a'} {nice(item)}",
        f"Gather whatever you're missing and craft {n} {nice(item)}. Use the crafting grid by hand (recipe book allowed if you'd normally use it).",
        f"craft item=minecraft:{item} count={n}", d, ["craft", item])
for t in [
    ("Craft a full set of stone tools from nothing", "Starting with an empty inventory, punch a tree and end up with stone pickaxe, axe, shovel and sword.", "craft set=stone_tools from=nothing", 2),
    ("Craft a full set of iron armor", "Mine, smelt and craft iron helmet, chestplate, leggings and boots.", "craft set=iron_armor", 4),
    ("Craft a full set of iron tools", "Craft iron pickaxe, axe, shovel, sword and hoe.", "craft set=iron_tools", 3),
    ("Craft using only shift-click", "Craft 64 planks, sticks and torches using shift-click to mass-craft.", "craft bulk=true method=shift_click", 1),
    ("Craft from the recipe book only", "Craft 5 different items using only the recipe book's auto-fill.", "craft count=5 method=recipe_book", 1),
    ("Craft by hand placing items manually", "Craft 5 different items by dragging ingredients into the grid one by one (no recipe book).", "craft count=5 method=manual", 1),
    ("Drag-split ingredients across the grid", "Craft 4 stone slabs/stairs using left-drag to split stacks evenly.", "craft method=drag_split", 2),
]:
    add("crafting", t[0], t[1], t[2], t[3], ["craft", "menus"])

# ------------------------------------------------------------------ smelting & cooking
for item, out, n, d in [
    ("raw_iron", "iron_ingot", 8, 2), ("raw_gold", "gold_ingot", 4, 2), ("raw_copper", "copper_ingot", 8, 2),
    ("sand", "glass", 16, 1), ("cobblestone", "stone", 16, 1), ("stone", "smooth_stone", 8, 2), ("oak_log", "charcoal", 8, 1),
    ("clay_ball", "brick", 8, 2), ("cactus", "green_dye", 4, 2), ("netherrack", "nether_brick", 8, 3), ("wet_sponge", "sponge", 1, 5),
    ("beef", "cooked_beef", 8, 2), ("porkchop", "cooked_porkchop", 8, 2), ("chicken", "cooked_chicken", 6, 2),
    ("mutton", "cooked_mutton", 6, 2), ("cod", "cooked_cod", 4, 2), ("salmon", "cooked_salmon", 4, 2), ("potato", "baked_potato", 8, 2),
    ("kelp", "dried_kelp", 16, 2), ("rabbit", "cooked_rabbit", 2, 3), ("ancient_debris", "netherite_scrap", 2, 5),
    ("sandstone", "smooth_sandstone", 8, 2), ("quartz_block", "smooth_quartz", 4, 4), ("clay", "terracotta", 8, 2),
    ("chorus_fruit", "popped_chorus_fruit", 4, 5), ("sea_pickle", "lime_dye", 2, 4), ("stone_bricks", "cracked_stone_bricks", 4, 3),
    ("wet_sponge", "sponge", 1, 5),
]:
    add("smelting", f"Smelt {n} {nice(out)}", f"Get {n} {nice(item)} and smelt/cook them into {nice(out)} in a furnace (or smoker/blast furnace). Pick a sensible fuel.",
        f"smelt input=minecraft:{item} output=minecraft:{out} count={n}", d, ["furnace", out])
for t in [
    ("Run 3 furnaces at once", "Load three furnaces with ore and fuel at the same time and collect all output.", "smelt parallel=3", 3),
    ("Fuel a furnace with a lava bucket", "Use a lava bucket as furnace fuel to smelt a stack.", "smelt fuel=lava_bucket count=64", 3),
    ("Cook food on a campfire", "Place a campfire and cook 4 raw meat on it.", "cook station=campfire count=4", 2),
    ("Collect furnace XP", "Smelt 16 of anything, then take the output to collect the stored XP.", "smelt count=16 collect_xp=true", 1),
]:
    add("smelting", t[0], t[1], t[2], t[3], ["furnace"])

# ------------------------------------------------------------------ combat
MOBS = [("zombie", 2), ("skeleton", 2), ("creeper", 3), ("spider", 2), ("enderman", 4), ("witch", 4), ("slime", 3),
        ("drowned", 3), ("husk", 2), ("stray", 3), ("pillager", 3), ("phantom", 4), ("cave_spider", 3), ("silverfish", 2),
        ("zombie_villager", 2), ("bogged", 3), ("breeze", 4), ("blaze", 4), ("ghast", 5), ("wither_skeleton", 5),
        ("magma_cube", 3), ("hoglin", 4), ("piglin", 3), ("zombified_piglin", 3), ("guardian", 5), ("vindicator", 4), ("endermite", 3)]
for mob, d in MOBS:
    for n in (1, 3) if d <= 3 else (1,):
        add("combat", f"Kill {n} {nice(mob)}" if n > 1 else f"Kill {'an' if nice(mob)[0] in 'aeiou' else 'a'} {nice(mob)}", f"Find and kill {n} {nice(mob)} using whatever you'd normally fight with. Don't die.",
            f"kill entity=minecraft:{mob} count={n}", d, ["combat", mob])
for weapon in ("sword", "axe", "bow", "crossbow"):
    for mob in ("zombie", "skeleton", "spider"):
        add("combat", f"Kill a {nice(mob)} with only a {weapon}", f"Kill a {nice(mob)} using only a {weapon}.",
            f"kill entity=minecraft:{mob} count=1 weapon={weapon}", 2 + (weapon in ("bow", "crossbow")), ["combat", weapon])
for t in [
    ("Survive a full night outside", "Stay outdoors (no hiding in a shelter) from dusk until sunrise, fighting what comes.", "survive night=1 shelter=false", 4),
    ("Block 5 skeleton arrows with a shield", "Hold up a shield and block 5 arrows from skeletons.", "block projectiles=5 with=shield", 3),
    ("Fight 3 mobs at once", "Take on 3+ hostile mobs at the same time and win.", "kill hostile count=3 simultaneous=true", 4),
    ("Critical-hit 5 times", "Land 5 critical hits (jump-attacks) on mobs.", "attack crit=5", 3),
    ("Sweep attack a group", "Hit 2+ mobs with one sword sweep.", "attack sweep targets>=2", 3),
    ("Kill a creeper without it exploding", "Kill a creeper before it blows up.", "kill entity=minecraft:creeper explode=false", 3),
    ("Shoot a mob from 30+ blocks", "Kill a mob with a bow from at least 30 blocks away.", "kill weapon=bow distance>=30", 4),
    ("Retreat and heal mid-fight", "During a fight, disengage, eat to heal, then return and win.", "fight retreat_heal=true", 3),
    ("Pillar up to escape mobs", "When surrounded at night, pillar up 3 blocks and fight from above.", "escape mobs method=pillar", 2),
    ("Kill a mob in water", "Kill a drowned or other mob while you're swimming.", "kill medium=water", 3),
    ("Defend a villager", "Protect a villager from zombies during the night.", "defend entity=minecraft:villager", 4),
    ("Clear a dungeon room", "Kill all mobs in a spawner room and light it up.", "clear dungeon", 4),
    ("Fight in a cave with torches", "Clear the hostiles in a cave section while placing torches.", "clear cave light=true", 3),
    ("Kill a baby zombie", "Hunt down and kill a baby zombie.", "kill entity=minecraft:zombie baby=true", 3),
    ("Trap and kill an enderman with a 2-high roof", "Hide under a 2-block-high roof and fight an enderman from there.", "kill entity=minecraft:enderman method=low_roof", 4),
    ("Raid a pillager outpost", "Attack a pillager outpost and kill the pillagers there.", "raid structure=pillager_outpost", 5),
    ("Kill a spider jockey", "Find and kill both parts of a spider jockey.", "kill entity=spider_jockey", 5),
    ("Fight with your offhand shield up", "Kill 3 mobs while holding a shield and blocking between swings.", "fight shield=true count=3", 3),
    ("Win a fight at low health", "Engage a mob with 6 hearts or less and win without healing first.", "fight hp<=12 heal=false", 4),
    ("Kill a mob with fall damage", "Lure or knock a mob off a ledge so it dies from the fall.", "kill method=fall", 4),
    ("Kill a mob with lava", "Use a lava bucket to kill a mob.", "kill method=lava", 3),
    ("Use a trident in melee", "Kill a mob with a trident.", "kill weapon=trident", 5),
    ("Strafe and shoot a skeleton", "Kill a skeleton with a bow while strafing to dodge its arrows.", "kill entity=minecraft:skeleton weapon=bow strafe=true", 4),
    ("Knock back a mob off a cliff", "Use knockback (sprint hit or knockback enchant) to send a mob off a cliff.", "attack knockback_into=void_or_drop", 4),
]:
    add("combat", t[0], t[1], t[2], t[3], ["combat"])

# ------------------------------------------------------------------ animals
for a in ("cow", "sheep", "pig", "chicken", "rabbit", "goat", "horse", "llama", "bee", "fox", "turtle", "frog", "camel", "armadillo"):
    food = {"cow": "wheat", "sheep": "wheat", "pig": "carrot", "chicken": "wheat_seeds", "rabbit": "carrot", "goat": "wheat",
            "horse": "golden_carrot", "llama": "hay_block", "bee": "flowers", "fox": "sweet_berries", "turtle": "seagrass",
            "frog": "slime_ball", "camel": "cactus", "armadillo": "spider_eye"}[a]
    d = 2 if a in ("cow", "sheep", "pig", "chicken") else 4
    add("animals", f"Breed two {nice(a)}s", f"Find two {nice(a)}s and breed them using {nice(food)}.", f"breed entity=minecraft:{a} food=minecraft:{food}", d, ["breed", a])
for a in ("cow", "sheep", "pig", "chicken"):
    add("animals", f"Lead a {a} 30 blocks", f"Put a lead on a {a} and walk it 30 blocks to a pen.", f"lead entity=minecraft:{a} distance=30", 3, ["lead", a])
    add("animals", f"Lure a {a} with food into a pen", f"Hold its favourite food and lure a {a} into a fenced pen, closing the gate behind it.", f"lure entity=minecraft:{a} into=pen", 2, ["lure", a])
    add("animals", f"Hunt 3 {a}s for food", f"Kill 3 {a}s and collect their meat.", f"kill entity=minecraft:{a} count=3", 1, ["hunt", a])
for a, item, d in [("wolf", "bone", 3), ("cat", "cod", 3), ("horse", "nothing (ride until tame)", 3), ("parrot", "wheat_seeds", 4),
                   ("donkey", "nothing (ride until tame)", 3), ("llama", "nothing (ride until tame)", 4), ("ocelot", "cod (trust)", 4), ("fox", "breed baby to trust", 5)]:
    add("animals", f"Tame a {a}", f"Tame a {a} using {item}.", f"tame entity=minecraft:{a}", d, ["tame", a])
for t in [
    ("Milk a cow", "Use a bucket on a cow.", "use item=bucket on=minecraft:cow", 1),
    ("Shear 3 sheep", "Shear 3 sheep with shears.", "shear entity=minecraft:sheep count=3", 2),
    ("Dye a sheep and shear it", "Dye a sheep any color and shear the colored wool.", "dye entity=minecraft:sheep then=shear", 2),
    ("Saddle and ride a horse", "Put a saddle on a tamed horse and ride it.", "ride entity=minecraft:horse saddle=true", 3),
    ("Name an animal with a name tag", "Rename a name tag in an anvil and use it on an animal.", "name entity=any via=name_tag", 4),
    ("Build a fenced animal pen", "Build a fenced pen at least 6x6 with a gate.", "build pen size=6x6", 2),
    ("Collect a bucket of fish", "Catch a live fish in a water bucket.", "bucket entity=fish", 3),
    ("Feed a baby animal to grow it", "Feed a baby animal until it grows up.", "feed baby until=adult", 3),
    ("Get your dog to sit and follow", "With a tamed wolf, toggle sitting, walk away, then call it back.", "pet command=sit_follow", 3),
    ("Trade with a villager", "Find a villager and complete one trade.", "trade with=minecraft:villager count=1", 3),
    ("Trade 3 times with one villager", "Complete 3 trades with the same villager.", "trade count=3", 4),
    ("Cure a zombie villager", "Weakness potion + golden apple to cure a zombie villager.", "cure entity=minecraft:zombie_villager", 5),
    ("Move a villager into a house", "Get a villager into a specific building (boat, minecart or luring).", "move entity=minecraft:villager into=house", 4),
    ("Barter with a piglin", "Drop gold for a piglin to barter (wear gold armor).", "barter with=minecraft:piglin", 4),
]:
    add("animals", t[0], t[1], t[2], t[3], ["animals"])

# ------------------------------------------------------------------ farming
for crop, seed, d in [("wheat", "wheat_seeds", 1), ("carrots", "carrot", 2), ("potatoes", "potato", 2), ("beetroots", "beetroot_seeds", 2),
                      ("pumpkin", "pumpkin_seeds", 3), ("melon", "melon_seeds", 3), ("sugar_cane", "sugar_cane", 2),
                      ("nether_wart", "nether_wart", 4), ("cocoa", "cocoa_beans", 4), ("sweet_berry_bush", "sweet_berries", 2),
                      ("bamboo", "bamboo", 2), ("cactus", "cactus", 2), ("torchflower", "torchflower_seeds", 5)]:
    add("farming", f"Plant 16 {nice(seed)}", f"Prepare the right ground and plant 16 {nice(seed)}.", f"plant item=minecraft:{seed} count=16", d, ["farm", crop])
    add("farming", f"Harvest and replant a {nice(crop)} farm", f"Harvest fully-grown {nice(crop)} and replant everything you harvested.", f"harvest crop=minecraft:{crop} replant=true", d + 1, ["farm", crop])
for size in (5, 9, 15):
    add("farming", f"Till a {size}x{size} farm plot with water", f"Till a {size}x{size} patch of dirt with a hoe, with water in reach of every block.", f"till size={size}x{size} water=true", 2 + (size > 9), ["farm", "hoe"])
for t in [
    ("Bone meal a tree to grow it", "Plant a sapling and grow it instantly with bone meal.", "bonemeal target=sapling", 2),
    ("Fill a composter", "Fill a composter until it gives bone meal.", "compost until=bone_meal", 2),
    ("Make an infinite water source", "Dig a 2x2 hole and make an infinite water source.", "build infinite_water", 1),
    ("Light up a farm to stop mob spawns", "Place torches/lanterns so your farm is fully lit.", "light area=farm", 2),
    ("Fence in your farm", "Put a fence around your crop field with a gate.", "fence area=farm", 2),
    ("Build a simple sugar cane farm", "Build a row of sugar cane next to water, at least 10 plants.", "build farm=sugar_cane size=10", 2),
    ("Grow a giant mushroom", "Bone meal a mushroom into a huge mushroom.", "bonemeal target=mushroom", 4),
    ("Grow a 2x2 jungle/spruce tree", "Plant 4 saplings in a square and grow a giant tree.", "bonemeal target=sapling_2x2", 4),
    ("Harvest crops with water", "Flush a mature crop row with water and collect the drops.", "harvest method=water", 3),
    ("Set up a chicken egg farm", "Hatch chickens from eggs and keep them penned.", "build farm=chicken", 3),
]:
    add("farming", t[0], t[1], t[2], t[3], ["farm"])

# ------------------------------------------------------------------ building
MATS = ["cobblestone", "oak_planks", "stone_bricks", "spruce_planks", "sandstone", "bricks", "glass", "deepslate_bricks"]
for m in MATS:
    for n in (10, 20):
        add("building", f"Build a {n}-long {nice(m)} wall, 3 high", f"Build a straight wall {n} blocks long and 3 high out of {nice(m)}.", f"build wall material=minecraft:{m} length={n} height=3", 2 + (n > 10), ["build", m])
    add("building", f"Build a 10-high {nice(m)} tower", f"Build a hollow 3x3 tower 10 high out of {nice(m)} with a way to climb it.", f"build tower material=minecraft:{m} size=3x3 height=10", 3, ["build", m])
    add("building", f"Lay a 7x7 {nice(m)} floor", f"Build a flat 7x7 floor of {nice(m)}.", f"build floor material=minecraft:{m} size=7x7", 2, ["build", m])
    add("building", f"Build a 5x5 {nice(m)} hut with a roof and door", f"Build a small 5x5 enclosed hut of {nice(m)} with a door and a roof.", f"build hut material=minecraft:{m} size=5x5", 3, ["build", m])
for t in [
    ("Build a dirt shelter before night", "Before the first night ends, build an enclosed shelter (any blocks) and get inside.", "build shelter before=night", 2),
    ("Build a 7x7 house with windows", "Build a 7x7 house with walls, a roof, a door and at least 4 windows.", "build house size=7x7 windows>=4", 4),
    ("Build a two-story house", "Build a house with 2 floors and stairs or a ladder between them.", "build house floors=2", 5),
    ("Build a pitched roof with stairs", "Put a pitched (sloped) roof on a building using stair blocks.", "build roof style=pitched", 4),
    ("Build a 20-long bridge over water", "Build a 3-wide bridge with railings over water, 20 long.", "build bridge length=20 width=3 rails=true", 3),
    ("Build a 3x3 staircase up a hill", "Build a proper staircase with stair blocks up a slope.", "build stairs terrain=hill", 2),
    ("Build a lighthouse", "Build a tall tower with a light source at the top near water.", "build lighthouse", 5),
    ("Build a pool 5x8", "Dig and line a 5x8 swimming pool and fill it with water.", "build pool size=5x8", 3),
    ("Build a gravel/path road 50 blocks", "Make a 3-wide path (dirt path, gravel or stone) 50 blocks long.", "build road length=50 width=3", 3),
    ("Build a nether portal", "Build an obsidian nether portal frame and light it.", "build nether_portal", 4),
    ("Build a nether portal without diamond pick", "Build a nether portal using lava + water casting (no diamond pickaxe).", "build nether_portal method=cast", 5),
    ("Build a dock on the water", "Build a wooden dock extending at least 8 blocks into water.", "build dock length=8", 3),
    ("Build a treehouse", "Build a platform with walls in a tree, reachable by ladder.", "build treehouse", 4),
    ("Build a fence garden with flowers", "Fence a 5x5 garden and plant flowers in it.", "build garden size=5x5", 2),
    ("Build a well", "Build a decorative well with water in it.", "build well", 3),
    ("Build a statue of yourself", "Build a 2-block-wide pixel statue of a player.", "build statue", 4),
    ("Build a pixel-art heart", "Build a heart shape out of red wool or concrete, standing up.", "build pixel_art shape=heart", 3),
    ("Build a mob-proof perimeter", "Surround a 15x15 area with a 2-high wall and light inside.", "build perimeter size=15x15", 4),
    ("Build a skybridge 30 blocks", "From the top of a pillar, build a bridge 30 blocks across at height.", "build skybridge length=30", 4),
    ("Build stairs to the sky 20 high", "Build a spiral or straight staircase 20 blocks up.", "build staircase height=20", 3),
    ("Decorate a room interior", "Furnish a room with a bed, chest, crafting table, furnace, carpet and lights.", "decorate room", 3),
    ("Replace a wall's material", "Break and replace every block of an existing 5x3 wall with a new material.", "replace wall material=any", 2),
    ("Fill a hole in the ground", "Fill a 3x3x3 hole back in until it's flat with the ground.", "fill hole size=3x3x3", 1),
    ("Remove a structure you built", "Break down a structure you built earlier and pick everything up.", "demolish own_structure", 2),
    ("Build a farmhouse with a barn", "Build a house next to a bigger barn with a fenced yard.", "build farmstead", 5),
    ("Build a cobblestone generator", "Build a lava/water cobblestone generator and mine 16 cobble from it.", "build cobble_generator then=mine 16", 4),
    ("Build an arch", "Build a stone arch over a path, at least 5 wide.", "build arch width=5", 3),
    ("Place 20 torches evenly along a path", "Walk a path and place a torch every 8 blocks, 20 torches total.", "place item=torch spacing=8 count=20", 2),
    ("Build a 5x5 glass dome", "Build a small glass dome you can stand under.", "build dome material=glass size=5", 4),
    ("Build a mini castle wall with towers", "Build a wall with towers at both ends and battlements on top.", "build castle_wall", 5),
]:
    add("building", t[0], t[1], t[2], t[3], ["build"])

# ------------------------------------------------------------------ inventory & menus
for t in [
    ("Sort your inventory by type", "Rearrange your whole inventory so tools, blocks, food and misc are grouped.", "inventory sort by=type", 2),
    ("Set up your ideal hotbar", "Put sword, pickaxe, axe, shovel, food, blocks, torches, bucket and bed in your hotbar.", "inventory hotbar layout=standard", 2),
    ("Move everything into a chest", "Put all non-hotbar items into a chest using shift-click.", "inventory deposit target=chest keep=hotbar", 1),
    ("Take only ores out of a chest", "From a mixed chest, take only the ores/ingots.", "container withdraw filter=ores", 2),
    ("Organize a double chest", "Sort a messy double chest so similar items are in rows.", "container sort target=double_chest", 3),
    ("Split a stack in half", "Right-click to split stacks of 3 different items in half.", "inventory split count=3", 1),
    ("Spread a stack with drag", "Left-drag a stack across 8 slots to spread it evenly, then right-drag one each into 8 more.", "inventory drag_distribute", 2),
    ("Double-click to gather a stack", "Scatter an item across slots, then double-click to gather them back into one stack.", "inventory gather_stack", 1),
    ("Swap items with number keys", "In the inventory, hover items and use 1-9 to swap them into hotbar slots.", "inventory hotkey_swap count=5", 2),
    ("Swap to offhand with F", "Swap 3 different items into your offhand with F.", "inventory offhand_swap count=3", 1),
    ("Equip armor by shift-clicking", "Shift-click a full set of armor on from your inventory.", "equip armor method=shift_click", 1),
    ("Equip armor by right-clicking from hotbar", "Hold each armor piece and right-click to equip it.", "equip armor method=use", 1),
    ("Drop junk items", "Throw out all dirt, gravel, rotten flesh and other junk with Q / ctrl+Q.", "inventory drop filter=junk", 1),
    ("Throw items to a spot", "Throw 5 items one by one so they land on a specific block 3 away.", "inventory throw target=block count=5", 2),
    ("Pick block in creative", "In creative mode, use middle-click to grab 10 different blocks you're looking at.", "creative pick_block count=10", 1),
    ("Search the creative inventory", "In creative, search for and take 5 named items from the creative menu.", "creative search count=5", 1),
    ("Hotbar-scroll switching while running", "While sprinting, switch through every hotbar slot with the scroll wheel.", "hotbar scroll_all", 1),
    ("Number-key switching while fighting", "During a fight, switch between sword, food and shield using number keys.", "hotbar number_switch context=combat", 3),
    ("Refill a hotbar slot from inventory", "Use up a stack in your hotbar, then refill it from your inventory.", "inventory refill_hotbar", 1),
    ("Rename an item in an anvil", "Rename any item using an anvil.", "anvil rename", 3),
    ("Repair a tool in an anvil", "Combine two damaged tools in an anvil.", "anvil repair", 3),
    ("Enchant an item", "Use an enchanting table with lapis to enchant a tool or armor.", "enchant item=any", 4),
    ("Use a grindstone to disenchant", "Remove enchantments from an item with a grindstone.", "grindstone disenchant", 4),
    ("Cut stone with a stonecutter", "Use a stonecutter to make 8 stairs/slabs/bricks.", "stonecutter count=8", 2),
    ("Make a banner pattern in a loom", "Dye and pattern a banner using a loom.", "loom pattern=any", 3),
    ("Upgrade to netherite at a smithing table", "Apply a netherite upgrade template at a smithing table.", "smithing upgrade=netherite", 5),
    ("Apply an armor trim", "Use a smithing table to apply an armor trim.", "smithing trim=any", 5),
    ("Brew an awkward potion", "Brew water bottles + nether wart into awkward potions.", "brew potion=awkward", 4),
    ("Brew a potion of swiftness", "Brew a speed potion.", "brew potion=swiftness", 5),
    ("Brew a potion of healing", "Brew an instant health potion.", "brew potion=healing", 5),
    ("Brew a potion of fire resistance", "Brew a fire resistance potion.", "brew potion=fire_resistance", 5),
    ("Brew a splash potion", "Turn a potion into a splash potion with gunpowder.", "brew potion=splash_any", 5),
    ("Clone a map in a cartography table", "Copy a map in a cartography table.", "cartography clone", 3),
    ("Write a book and quill", "Write two pages in a book and quill, then sign it.", "book write pages=2 sign=true", 2),
    ("Put items in a shulker box", "Fill a shulker box and pick it up.", "container fill=shulker_box", 5),
    ("Use a hopper into a chest", "Set up a hopper into a chest and drop items in.", "hopper into=chest", 2),
    ("Load a furnace with hoppers", "Set up hoppers to feed a furnace's input and fuel.", "hopper furnace_auto", 3),
    ("Open and close every menu in your base", "Open and close each crafting/storage block in your base once.", "menus tour", 1),
    ("Navigate the pause menu", "Open the pause menu, open Options, change FOV and change it back, then resume.", "menu options change=fov revert=true", 1),
    ("Change a keybind and change it back", "Open Controls, rebind a key, test it, then restore it.", "menu controls rebind revert=true", 2),
    ("Check advancements screen", "Open the advancements screen and browse each tab.", "menu advancements browse", 1),
    ("Check statistics screen", "Open statistics and find how many blocks you've mined.", "menu statistics lookup=mined", 1),
    ("Use the recipe book search", "Open the recipe book, search for 3 items and craft them.", "recipe_book search=3", 1),
    ("Fill an ender chest", "Put your valuables into an ender chest.", "container fill=ender_chest", 4),
    ("Bundle items together", "Put several item types into a bundle and take them out again.", "bundle fill_and_empty", 3),
    ("Equip an elytra", "Swap your chestplate for an elytra in the inventory.", "equip item=elytra", 4),
    ("Put armor on an armor stand", "Place an armor stand and dress it with a full armor set.", "armor_stand dress", 2),
    ("Load a dispenser with arrows", "Place a dispenser and fill it with arrows.", "container fill=dispenser item=arrow", 2),
    ("Put a book on a lectern and read it", "Place a book on a lectern, flip through pages, take it back.", "lectern read", 2),
    ("Empty your inventory into chests by category", "Make 3 chests labelled with signs and sort your stuff into them.", "storage sort chests=3 labels=true", 3),
]:
    add("inventory", t[0], t[1], t[2], t[3], ["menus", "inventory"])

# ------------------------------------------------------------------ chat & commands
for msg in ["hello", "hi everyone", "good morning", "what's up?", "brb", "gg", "anyone want to trade?", "where is everyone",
            "I found diamonds!", "help, I'm lost", "going mining, back in a bit", "does anyone have spare iron?", "nice build!",
            "lol", "how do I make a beacon?", "let's go to the nether", "I'm at spawn", "goodnight"]:
    add("chat", f'Say "{msg}" in chat', f'Open chat with T and type "{msg}", then send it. Type it like you normally would (typos and corrections are fine).',
        f'chat say="{msg}"', 1, ["chat", "typing"])
for t in [
    ("Type a long chat message", "Type a 2-sentence message describing what you're doing right now.", 'chat say=<freeform> length=long'),
    ("Correct a typo before sending", "Type a sentence, deliberately go back and fix a word, then send.", "chat say=<freeform> edit=true"),
    ("Use chat history with the up arrow", "Open chat, press Up to recall your last message, edit it, send it.", "chat recall=up edit=true"),
    ("Cancel a chat message with Esc", "Start typing something, then change your mind and press Esc.", "chat cancel"),
    ("Open chat with / and run a command", "Press / to open chat already starting with a slash and run /help.", "command run=help open_with=slash"),
    ("Use tab completion for a command", "Type part of a command and complete it with Tab (e.g. /gam -> /gamemode).", "command tab_complete=true"),
    ("Use tab completion for a player name", "Type the first letters of your own name in chat and tab-complete it.", "chat tab_complete=player"),
    ("Send a private message", "Use /msg (or /tell) to whisper to yourself or a friend.", "command run=msg"),
    ("Reply in a conversation", "Ask a question in chat, read the response (or wait for someone), and reply.", "chat converse turns=2"),
    ("Copy coordinates into chat", "Press F3 to read your coordinates and type them into chat.", "chat say=coords"),
    ("Scroll back through chat", "Open chat and scroll up through the history with the mouse wheel, then close it.", "chat scroll_history"),
    ("Click a link/suggestion in chat", "Run a command that prints a clickable result (e.g. /locate) and click it.", "chat click_component"),
    ("Paste text into chat", "Copy something to the clipboard and paste it into chat with Ctrl+V.", "chat paste=true"),
]:
    add("chat", t[0], t[1], t[2], 1, ["chat"])
for cmd, desc in [
    ("/time set day", "Set the time to day."), ("/time set night", "Set the time to night."), ("/time query daytime", "Check the time."),
    ("/weather clear", "Clear the weather."), ("/weather rain", "Make it rain."), ("/weather thunder", "Start a thunderstorm."),
    ("/gamemode creative", "Switch to creative."), ("/gamemode survival", "Switch back to survival."), ("/gamemode spectator", "Switch to spectator, look around, switch back."),
    ("/difficulty peaceful", "Set difficulty to peaceful (and later back)."), ("/seed", "Look up the world seed."),
    ("/spawnpoint", "Set your spawn point where you stand."), ("/setworldspawn", "Set world spawn where you stand."),
    ("/tp ~ ~10 ~", "Teleport 10 blocks up."), ("/tp ~100 ~ ~", "Teleport 100 blocks east."),
    ("/give @s diamond 3", "Give yourself 3 diamonds."), ("/give @s oak_log 64", "Give yourself a stack of oak logs."),
    ("/effect give @s speed 30", "Give yourself speed for 30 seconds."), ("/effect clear @s", "Clear your effects."),
    ("/locate structure village_plains", "Locate the nearest plains village."), ("/locate biome desert", "Locate the nearest desert."),
    ("/clear @s dirt", "Clear all dirt from your inventory."), ("/xp add @s 10 levels", "Give yourself 10 levels."),
    ("/gamerule keepInventory true", "Turn on keepInventory."), ("/gamerule doDaylightCycle false", "Freeze the day cycle (and turn it back on)."),
    ("/summon cow", "Summon a cow next to you."), ("/kill @e[type=item]", "Clear all dropped items."),
    ("/fill ~-2 ~-1 ~-2 ~2 ~-1 ~2 stone", "Fill a 5x5 stone platform under you."), ("/setblock ~ ~ ~2 chest", "Place a chest with setblock."),
    ("/clone", "Clone a small structure to another spot with /clone."), ("/tellraw @s \"hi\"", "Send yourself a tellraw message."),
    ("/title @s title \"Hello\"", "Show yourself a title."), ("/say hello world", "Use /say."), ("/me waves", "Use /me."),
    ("/enchant @s sharpness 1", "Enchant your held sword with /enchant."), ("/list", "List online players."),
    ("/scoreboard objectives add deaths deathCount", "Create a deaths scoreboard and display it in the sidebar."),
    ("/trigger", "Try the /trigger command (it may say no objectives)."), ("/help gamemode", "Read help for /gamemode."),
]:
    add("commands", f"Run {cmd.split(' ')[0]}: {desc}", f"Open chat and run `{cmd}` (adapt arguments as needed). {desc}", f"command run=\"{cmd.lstrip('/')}\"", 1, ["command"])
for t in [
    ("Teleport to a friend or coordinates via command", "Use /tp to teleport to a specific coordinate you choose.", "command run=tp target=coords"),
    ("Build a platform with /fill then walk on it", "Use /fill to create a platform in the air, /tp onto it and walk around.", "command run=fill then=tp"),
    ("Use /locate then travel with /tp", "Locate a structure, then /tp there and look at it.", "command run=locate then=tp"),
    ("Undo a mistake with /fill air", "Place a messy blob of blocks, then remove it with /fill ... air.", "command run=fill replace=air"),
    ("Command chain: day, clear weather, heal", "Run /time set day, /weather clear and /effect give @s instant_health in a row.", "command chain=[time,weather,effect]"),
    ("Use a command with a selector", "Run a command using a target selector like @e[type=cow,distance=..10].", "command selector=true"),
    ("Fix a mistyped command", "Type a command with an error, read the red error, fix it and rerun.", "command error_recovery=true"),
]:
    add("commands", t[0], t[1], t[2], 2, ["command"])

# ------------------------------------------------------------------ redstone
for t in [
    ("Wire a lever to a door", "Place a door and open/close it with a lever.", "redstone door input=lever", 1),
    ("Pressure-plate door", "Make a door that opens automatically with pressure plates on both sides.", "redstone door input=pressure_plate", 1),
    ("Light a lamp with a button", "Wire a button to a redstone lamp 5 blocks away with dust.", "redstone lamp input=button distance=5", 2),
    ("Build a 2x2 piston door", "Build a working 2x2 flush piston door.", "redstone piston_door size=2x2", 5),
    ("Build a 1x2 piston door", "Build a simple 1x2 piston door with a lever.", "redstone piston_door size=1x2", 3),
    ("Build a repeater clock", "Make a repeater loop clock that blinks a lamp.", "redstone clock type=repeater", 4),
    ("Build an observer clock", "Make an observer clock (two observers facing each other).", "redstone clock type=observer", 3),
    ("Build a hopper item sorter", "Build a single-item hopper sorter slice.", "redstone sorter slices=1", 5),
    ("Build an automatic sugar cane farm", "Observer + piston sugar cane farm with hopper collection.", "redstone farm=sugar_cane", 5),
    ("Build a TNT launcher", "Build a simple TNT cannon and fire it (in a safe area).", "redstone tnt_cannon", 5),
    ("Build a daylight-sensor lamp", "Lamp that turns on at night via an inverted daylight detector.", "redstone lamp input=daylight_inverted", 3),
    ("Build a dispenser trap", "Tripwire that triggers a dispenser with arrows.", "redstone trap dispenser+tripwire", 4),
    ("Build an item elevator with droppers", "A dropper chain that moves items upward.", "redstone elevator=dropper height=5", 4),
    ("Build a bubble column elevator", "Soul sand bubble elevator 10 blocks tall.", "build elevator=bubble height=10", 4),
    ("Build a minecart station with a button", "Powered rail start + button + stop at the end.", "redstone minecart_station", 4),
    ("Build a hidden staircase", "Pistons that reveal a staircase when a lever is flipped.", "redstone hidden_stairs", 5),
    ("Build a combination lock", "A lock that only opens with 2 of 4 levers in the right state.", "redstone lock levers=4", 5),
    ("Build a note block melody", "Place 8 note blocks and tune them into a short tune triggered by repeaters.", "redstone note_melody length=8", 4),
    ("Build an AND gate", "Build an AND gate with two levers controlling a lamp.", "redstone gate=and", 3),
    ("Build an OR gate", "Two levers that both light the same lamp.", "redstone gate=or", 2),
    ("Build a NOT gate", "A lamp that's on when the lever is off (redstone torch inverter).", "redstone gate=not", 2),
    ("Build a T flip-flop", "Button toggles a lamp on/off using a T flip-flop.", "redstone flip_flop", 5),
    ("Build a comparator chest-fill indicator", "A lamp that lights when a chest has items.", "redstone comparator chest_indicator", 4),
    ("Build an auto-smelter", "Hoppers feed fuel and items into a furnace and collect output.", "redstone auto_smelter", 4),
    ("Build a crafter auto-craft", "Use a crafter + redstone pulse to auto-craft something.", "redstone crafter", 5),
    ("Power a rail line", "Lay 30 rails with powered rails every 8 blocks and ride it.", "redstone rail length=30", 4),
    ("Build a target-block shooting gallery", "Shoot a target block to light a lamp.", "redstone target_lamp", 3),
    ("Build a sculk sensor alarm", "A sculk sensor that rings a bell or lights a lamp when you walk by.", "redstone sculk_alarm", 5),
]:
    add("redstone", t[0], t[1], t[2], t[3], ["redstone"])

# ------------------------------------------------------------------ survival scenarios
for t in [
    ("First 10 minutes from a fresh spawn", "In a new world, do what you'd normally do in your first 10 minutes.", "survive fresh_world minutes=10", 3),
    ("Get iron tools from a fresh spawn", "From nothing, get an iron pickaxe as efficiently as you can.", "progress goal=iron_pickaxe from=nothing", 4),
    ("Get a full stomach", "Eat until your hunger bar is full, using food you gather.", "eat until=full", 2),
    ("Eat when hungry during a task", "Mine/build while letting hunger drop below 6 drumsticks, then eat.", "eat when=hunger<=12", 1),
    ("Sleep through the night", "Craft or find a bed and sleep through the night.", "sleep", 2),
    ("Set your spawn with a bed far from spawn", "Place a bed 200+ blocks from spawn and sleep in it.", "sleep place=far", 3),
    ("Escape a cave with low health", "With less than 4 hearts, get out of a cave to the surface safely.", "escape cave hp<8", 4),
    ("Recover your items after dying", "Die somewhere (or have died), then go back and pick everything up.", "recover death_items", 4),
    ("Put out a fire", "Start a fire (flint and steel on netherrack/wood) and put it out.", "extinguish fire", 2),
    ("Survive falling into lava", "Get out of lava quickly (use fire resistance if you prefer).", "escape lava", 5),
    ("Cross the nether to a fortress", "Enter the nether and find a nether fortress.", "find structure=fortress dimension=nether", 5),
    ("Get blaze rods", "Kill blazes and collect 3 blaze rods.", "gather item=minecraft:blaze_rod count=3", 5),
    ("Find a bastion remnant", "Find a bastion in the nether.", "find structure=bastion_remnant", 5),
    ("Collect 10 eyes of ender", "Craft 10 eyes of ender.", "craft item=minecraft:ender_eye count=10", 5),
    ("Navigate the nether with a portal link", "Build a portal in the nether 100 blocks from where you entered and use it.", "portal link distance=100", 5),
    ("Mine through a dark area with no torches", "Mine 20 blocks in a dark area without placing light, relying on your senses.", "mine dark=true length=20", 3),
    ("Prepare for a mining trip", "Gather food, torches, tools and blocks for a mining trip into your hotbar.", "prepare trip=mining", 2),
    ("Prepare for a nether trip", "Pack fire resistance, food, blocks, gold armor and tools.", "prepare trip=nether", 4),
    ("Speed-collect a stack of wood", "Collect 64 logs as fast as you can.", "gather item=log count=64 speed=true", 3),
    ("Speed-build a shelter in 60 seconds", "Build a closed shelter as fast as possible.", "build shelter time<=60", 2),
    ("Handle a creeper approaching while building", "While building, respond to a creeper sneaking up on you.", "react threat=creeper context=building", 4),
    ("Flee from a mob you can't fight", "Run from a dangerous mob (e.g. a group or a warden) to safety.", "flee threat=any", 3),
    ("Hide from a phantom attack", "When phantoms attack, get under cover and fight them.", "react threat=phantom", 4),
    ("Respond to taking fall damage", "Take a fall that hurts, then heal and continue.", "react event=fall_damage", 2),
    ("Go AFK safely", "Find a safe enclosed spot to stand still for a minute.", "afk safe=true", 1),
    ("Look around at a spawn point", "Stand still and look around in all directions at the scenery for 30 seconds.", "look around seconds=30", 1),
    ("Clean up after a creeper hole", "Fill in a creeper crater so the ground is level.", "repair crater", 2),
    ("Mine for and craft a bucket of water", "Craft a bucket and fill it with water.", "craft item=bucket then=fill_water", 2),
    ("Survive in a desert for a day", "Stay in a desert from morning to evening, finding food and water.", "survive biome=desert days=1", 4),
    ("Climb out of the void-side of a cliff", "Climb up a tall cliff face without pillaring.", "climb cliff pillar=false", 3),
]:
    add("survival", t[0], t[1], t[2], t[3], ["survival"])

# ------------------------------------------------------------------ utility & world interaction
for t in [
    ("Fill and empty a water bucket 5 times", "Fill a bucket from water and empty it somewhere else 5 times.", "bucket water cycles=5", 1),
    ("Pick up lava with a bucket", "Collect a lava source in a bucket.", "bucket lava fill=true", 2),
    ("Put out lava with water", "Turn a lava pool's surface into obsidian/cobble using water.", "neutralize lava with=water", 3),
    ("Place a sign with text", "Place a sign and write two lines of text on it.", "place sign lines=2", 1),
    ("Write on a hanging sign", "Craft and place a hanging sign with text.", "place hanging_sign lines=1", 3),
    ("Light up a 15x15 area", "Place torches so a 15x15 area has no dark spots.", "light area=15x15", 2),
    ("Throw an ender pearl to cross a gap", "Use an ender pearl to teleport across a ravine or onto a ledge.", "throw item=ender_pearl target=ledge", 4),
    ("Throw snowballs at a target", "Hit a mob or block with 5 snowballs.", "throw item=snowball hits=5", 2),
    ("Throw eggs to try to spawn chickens", "Throw 8 eggs.", "throw item=egg count=8", 2),
    ("Use a spyglass to scout", "Look through a spyglass at 3 distant things.", "use item=spyglass targets=3", 3),
    ("Read a map while walking", "Hold a map while walking 100 blocks and use it to navigate.", "navigate using=map distance=100", 3),
    ("Use flint and steel to light a campfire", "Light a campfire or nether portal with flint and steel.", "use item=flint_and_steel", 2),
    ("Ring a bell", "Find or craft a bell and ring it.", "use block=bell", 3),
    ("Use a jukebox", "Put a music disc into a jukebox and take it back out.", "use block=jukebox", 4),
    ("Use a smoker and blast furnace side by side", "Cook food in a smoker while smelting ore in a blast furnace at the same time.", "smelt stations=[smoker,blast_furnace]", 3),
    ("Use a grindstone/anvil interaction in sequence", "Repair with anvil, then disenchant leftovers with a grindstone.", "menus anvil_then_grindstone", 4),
    ("Make a waypoint with a lodestone compass", "Use a compass on a lodestone and follow it back.", "use item=compass on=lodestone", 5),
    ("Use a bonemeal on grass for flowers", "Bone meal grass blocks to grow flowers and tall grass.", "bonemeal target=grass", 1),
    ("Trim a sheep pen with shears", "Use shears to remove leaves/vines in an area.", "shear blocks=leaves count=10", 2),
    ("Strip logs with an axe", "Right-click 8 logs with an axe to strip them.", "use item=axe on=log action=strip count=8", 1),
    ("Make dirt paths with a shovel", "Right-click grass with a shovel to make a 10-block path.", "use item=shovel on=grass action=path count=10", 1),
    ("Wax copper with honeycomb", "Wax a copper block with honeycomb.", "use item=honeycomb on=copper_block", 4),
    ("Scrape copper with an axe", "Scrape oxidation off copper with an axe.", "use item=axe on=copper action=scrape", 4),
    ("Fill a cauldron with water", "Fill a cauldron and take a bottle of water from it.", "use block=cauldron fill=water", 3),
    ("Use a boat to carry an animal", "Put an animal in a boat and row it somewhere.", "boat carry=animal", 4),
    ("Light TNT and run", "Place and light a TNT in a safe area, then get away in time.", "use block=tnt flee=true", 3),
    ("Use a crossbow with fireworks", "Load a firework into a crossbow and shoot it.", "use item=crossbow ammo=firework", 5),
    ("Brush suspicious sand/gravel", "Find suspicious sand/gravel and brush it.", "use item=brush on=suspicious_block", 5),
    ("Use a respawn anchor", "Charge a respawn anchor with glowstone and set spawn (in the nether).", "use block=respawn_anchor", 5),
    ("Place item frames with items", "Place 3 item frames and put items in them, rotating one.", "place item_frame count=3 fill=true", 2),
]:
    add("utility", t[0], t[1], t[2], t[3], ["utility"])

# ------------------------------------------------------------------ camera / aim (pure looking behavior)
for t in [
    ("Look at 5 animals in turn", "Without moving, find 5 animals around you and put your crosshair on each one.", "look targets=animals count=5", 1),
    ("Follow a moving mob with your crosshair for 20s", "Keep your crosshair on a walking animal or mob for 20 seconds.", "track entity=any seconds=20", 2),
    ("Scan the horizon 360 degrees", "Slowly turn a full circle looking at the horizon.", "look sweep=360", 1),
    ("Look up and down a tall structure", "Look from the bottom to the top of a tall tree/cliff and back.", "look sweep=vertical", 1),
    ("Snap aim between two targets", "Quickly flick your crosshair back and forth between two blocks 90 degrees apart 10 times.", "aim flick targets=2 reps=10", 2),
    ("Aim at a block 50 blocks away and mine nothing", "Put your crosshair on a specific distant block and hold it steady for 5 seconds.", "aim hold distance=50 seconds=5", 1),
    ("Shoot 5 arrows at a target block", "Place a target 20 blocks away and hit it 5 times with a bow.", "aim bow target=block hits=5 distance=20", 3),
    ("Lead a moving target with a bow", "Hit a moving animal with an arrow, leading it.", "aim bow target=moving", 4),
    ("Look around while walking", "Walk 50 blocks while freely looking around at the scenery (not just forward).", "walk distance=50 look=free", 1),
    ("Check behind you while running", "Sprint 50 blocks and glance back over your shoulder 3 times.", "run distance=50 look_back=3", 2),
    ("Inspect blocks with F3 crosshair", "Look at 10 different blocks and read their names from F3's targeted-block panel.", "look inspect count=10 f3=true", 1),
    ("Find a sound source", "When you hear a mob (or make a sound), turn to face where it came from.", "look toward=sound", 2),
    ("React to getting hit from behind", "Let a mob hit you from behind, then spin and fight it.", "react hit_from=behind", 3),
    ("Look at the sky at night", "At night, look up at the stars/moon and track the moon for a bit.", "look target=moon", 1),
    ("Place blocks while looking in different directions", "Place 20 blocks on different faces around you while turning.", "place count=20 look=varied", 1),
    ("Third-person look-around", "Switch to third person (F5), look around, then switch back.", "camera third_person then=back", 1),
    ("Zoom with spyglass on a far mob", "Use a spyglass to watch a mob far away for 10 seconds.", "look via=spyglass seconds=10", 3),
    ("Precision-place blocks on a pattern", "Place a 5x5 checkerboard pattern on a wall.", "place pattern=checkerboard size=5x5", 2),
    ("Break blocks in a circle around you", "Break 8 blocks around you at eye level in a ring.", "break ring count=8", 1),
    ("Track a flying mob", "Keep your crosshair on a bat, parrot, bee or phantom for 10 seconds.", "track entity=flying seconds=10", 3),
]:
    add("camera", t[0], t[1], t[2], t[3], ["camera", "aim"])

# ------------------------------------------------------------------ compound / multi-step (closest to "high-level command")
for t in [
    ("Get 3 iron ingots", "Mine iron ore and smelt it into 3 ingots.", "obtain item=minecraft:iron_ingot count=3", 3),
    ("Get a stack of torches", "Get coal/charcoal and sticks and craft 64 torches.", "obtain item=minecraft:torch count=64", 3),
    ("Get a bed", "Get 3 wool and planks and craft a bed.", "obtain item=bed count=1", 3),
    ("Get a shield", "Get iron and planks and craft a shield.", "obtain item=minecraft:shield count=1", 3),
    ("Get a full set of leather armor", "Kill cows for leather and craft all four pieces.", "obtain set=leather_armor", 4),
    ("Get 10 bread", "Farm wheat and craft 10 bread.", "obtain item=minecraft:bread count=10", 4),
    ("Get a stack of cooked food", "Hunt/cook until you have 64 cooked food items.", "obtain item=cooked_food count=64", 4),
    ("Get a diamond pickaxe", "Get 3 diamonds and craft a diamond pickaxe.", "obtain item=minecraft:diamond_pickaxe", 5),
    ("Get a bucket of milk", "Craft a bucket and milk a cow.", "obtain item=minecraft:milk_bucket", 3),
    ("Get a fishing rod and catch a fish", "Get string, craft a rod, catch a fish.", "obtain item=fish via=fishing_rod", 3),
    ("Get an enchanted book", "Enchant a book at an enchanting table or trade/fish one.", "obtain item=minecraft:enchanted_book", 5),
    ("Get 32 glass", "Gather sand and smelt 32 glass.", "obtain item=minecraft:glass count=32", 3),
    ("Get 64 stone bricks", "Mine stone, smelt cobble to stone, craft 64 stone bricks.", "obtain item=minecraft:stone_bricks count=64", 4),
    ("Get a map of your area", "Get paper and a compass and craft/fill a map.", "obtain item=minecraft:filled_map", 4),
    ("Get obsidian x10", "Collect 10 obsidian (diamond pick or casting).", "obtain item=minecraft:obsidian count=10", 5),
    ("Get a golden apple", "Get gold and an apple and craft a golden apple.", "obtain item=minecraft:golden_apple", 4),
    ("Get a crossbow", "Get string, sticks, iron and a tripwire hook and craft a crossbow.", "obtain item=minecraft:crossbow", 4),
    ("Get a saddle", "Find a saddle in a chest, by fishing or trading.", "obtain item=minecraft:saddle", 5),
    ("Set up a starter base", "Build a shelter with a bed, chest, furnace and crafting table inside.", "establish base=starter", 4),
    ("Stock a base with resources", "Fill a chest with a stack each of logs, cobble, coal and food.", "stock base=chest items=4", 4),
    ("Light and secure your base", "Make sure your base has no spots where mobs can spawn inside or nearby.", "secure base", 3),
    ("Prepare for night", "Before dusk: food, a shelter or bed, a weapon and light.", "prepare for=night", 3),
    ("Relocate your stuff to a new base", "Move all items from one chest to a new chest 50+ blocks away.", "relocate storage distance=50", 3),
    ("Explore, mine and return before night", "Go out exploring/mining for a day and be back home before night.", "expedition return_by=night", 4),
    ("Upgrade from stone to iron gear", "Replace your stone tools with iron ones.", "upgrade tools from=stone to=iron", 4),
]:
    add("compound", t[0], t[1], t[2], t[3], ["compound", "goal"])


# ------------------------------------------------------------------ balance to exactly TARGET, keeping variety
def total():
    return sum(len(v) for v in cats.values())


print("generated before trim:", total())
while total() > TARGET:
    biggest = max(cats, key=lambda c: len(cats[c]))
    # remove from the middle of the param-generated block so first and last kinds both survive
    lst = cats[biggest]
    lst.pop(len(lst) // 2)
if total() < TARGET:
    raise SystemExit(f"only {total()} tasks -- add more templates")

tasks = []
n = 0
for cat, lst in cats.items():
    for t in lst:
        n += 1
        tasks.append(OrderedDict([("id", f"T{n:04d}"), ("cat", t["cat"]), ("title", t["title"]), ("desc", t["desc"]),
                                  ("cmd", t["cmd"]), ("diff", max(1, min(5, int(t["diff"])))), ("tags", t["tags"])]))

out = os.path.join(os.path.dirname(__file__), "..", "src", "main", "resources", "assets", "mimic", "tasks.json")
with open(out, "w", encoding="utf-8") as f:
    json.dump(tasks, f, indent=1, ensure_ascii=False)
print("wrote", len(tasks), "tasks")
for cat, lst in cats.items():
    print(f"  {cat:12s} {len(lst)}")
