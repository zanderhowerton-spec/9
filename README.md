# NPCLife – autonomous player-like behaviour for Citizens2 (Paper 1.21.11)

An *addon* for Citizens2 (it does not modify or replace Citizens). Adds a persistent `npclife` trait
to NPCs and a single scheduler that drives per-NPC "brains".

## Build
Requires JDK 21 and Maven.

    mvn package            # -> target/NPCLife-0.11.0.jar

No local JDK? Push this folder to a GitHub repo; the included workflow
(.github/workflows/build.yml) builds the jar and attaches it as a downloadable artifact.

If Maven can't resolve Citizens, open https://maven.citizensnpcs.co/repo/net/citizensnpcs/citizens-main/
and set `<citizens.version>` in pom.xml to a version that exists there.

## Install
1. Install Citizens (a build supporting 1.21.11) and put NPCLife-0.11.0.jar in `plugins/`.
2. Restart. Look for `NPCLife enabled. Head control: ...` in the console.

## 60-second test
    /npc create Bob            (spawn point becomes Bob's wander centre)
    /npcx behavior set explorer
    /npcx behavior enable
    /npcx debug                (shows what he is doing right now)

20 NPCs, all different:

    /npcx select all
    /npcx behavior randomize
    /npcx behavior enable

Other examples:

    /npcx behavior probability jump 30
    /npcx behavior cooldown jump 5-15
    /npcx behavior toggle sneak_spam off
    /npcx behavior save mycharacter       (then: /npcx behavior set mycharacter)
    /npcx wander radius 60
    /npcx wander center                   (reset centre to where the NPC stands)
    /npcx look player Steve   |   /npcx look rotate 90 10   |   /npcx look 100 64 200   |   /npcx look stop
    /npcx jump toggle  |  /npcx sprint toggle  |  /npcx sneak spam 5
    /npcx hotbar DIAMOND_SWORD,APPLE,TORCH    (SWAP_ITEM cycles these)
    /npcx interact   /npcx wave   /npcx swing

Probabilities are percent chances rolled at every "think" (each NPC thinks every `think-min..think-max`
seconds, default 0.6-1.8 s). Each roll is independent, so timing is never periodic.

## How it works
* One repeating task for all NPCs. Brains with no real player within `active-range` are skipped.
* Actions occupy channels: HEAD, MOVE, JUMP, SPRINT, SNEAK, HAND. Different channels run in parallel
  (walk + look + jump). A busy channel can only be taken by a higher-priority action (FLEE > APPROACH > WALK > IDLE).
* Every action has a duration/timeout; walking has stuck detection; failed walks get a longer cooldown.
* Wander boundary: targets are clamped inside the radius, checked again every second; an NPC that ends up outside
  is walked back (teleported to the centre after 15 s if it cannot). `max-wander-radius` (default 100) is a hard cap.
  Don't also enable Citizens' own Wander on the same NPC; NPCLife's WALK action replaces it.

## New in 0.11.0 - for recording
Everything here is normal Minecraft: no mod and no resource pack needed, and everybody on the server sees it.
- **Every command fills itself in while you type:** the words, every setting, every value, and the names of your teams, armies, kits, routes, scenes and players. Hold the mouse over a suggestion and it says what it does and which numbers are allowed. `/npcx help` shows all commands by subject: click one to see everything it can do, click again to put it into your chat line. `/npcx help army patrol` goes straight there.
- **Battles:** `/npcx battle start <team|army> <team|army>` - both sides line up facing each other, a countdown, a horn, and they charge. Bars at the top show how many are left, every kill is named above the hotbar, the winners celebrate, and the best three are named. `countdown=5 rounds=3 width=20 distance=50 lineup=no time=300`. `show=no`: nothing of that on the screen, for a clean picture. Players who are in one of the teams fight along. The side that's losing hits harder, so it stays exciting to the end; `close=no` = an honest fight (default: `battle.close` in config.yml). `king=yes`: each side has a king (a crown over his head, a glow, twice the health), and whoever loses his king loses the battle. `length=120`: about how long it should take; if it drags on, the soldiers' hits slowly get harder (default 180 seconds, `length=0` = as long as it takes; hits on and by real players are always normal).
- **Another take:** `/npcx battle again` puts everybody back where he stood, alive, with everything he had, clears away what was dropped, and starts the countdown again. `/npcx battle reset` only puts them back. The same for any scene of yours: `/npcx scene save <name>`, `/npcx scene reset [name]`.
- **Duels:** `/npcx duel <a> <b>` - two soldiers, teams (they send their leader or their best man) or players fight one against one, and their people stand in a ring round them and cheer. `ring=no countdown=3 length=60`, `then=battle`: afterwards the two sides go for each other.
- **Boss fights:** `/npcx boss [name] [health=300] [size=2.5] [damage=1.5] [color=purple]` - the selected NPC becomes a giant with a health bar at the top of the screen. He can hardly be pushed around, never runs away, and jumps now and then and comes down so hard that everybody round him is thrown into the air. `/npcx boss off`.
- **Out of the sky:** `/npcx army drop [here|<player>|<enemy>]` - elytra soldiers dive down from high up, winding round each other with smoke behind them, and land in a ring round you, or round the enemy and go for him. `height=140 radius=7 trail=rainbow`.
- **Ambush:** `/npcx army ambush [<enemy>] [distance=10]` - they lie flat (or `pose=crouch`), without a name over their heads, until an enemy comes close or you say `ambush now`. Then a horn, and they're all at him.
- **Torches at night:** `/npcx army torches on|soul|lantern|redstone|candle|off [share=50%]` - in the left hand, and the light goes with them. Nothing is placed in the world. In a fight they put them away.
- **Arrow volleys:** `/npcx army volley <enemy|here|x y z> [waves=3] [pause=2] [fire=yes] [spread=2.5]` - everyone raises his bow, draws, holds, and they all let go at once. Nobody needs a bow or arrows for it.
- **Shield wall:** `/npcx army wall [blocks]` - soldiers in a line-up raise their shields and walk forward in step; `wall stop`.
- **War cry, chant, salute, bow, celebrate:** `/npcx army warcry [text]`, `chant <text>`, `salute [seconds]`, `bow [seconds]`, `celebrate [seconds]`.
- **They do what you do:** `/npcx army mimic on|off` - walk, jump, crouch, hit and look, all of them a split second after you.
- **Words on the ground:** `/npcx army write <text>` - they stand as letters in front of you, to be read from above.
- **Poses:** `/npcx army pose salute|point|raise|present|block|aim|horn|sit|lie|crawl|kneel|none [seconds=]`, and `/npcx pose ...` for the selected one.
- **Speech bubbles:** `/npcx say <text>` over the head of the selected NPC, letter by letter; `/npcx chat <text>` in the chat, like a player.
- **How they look:** `/npcx army uniform <team|color|off>` (their armor dyed - it protects exactly as before), `banner` (a flag over the head, `share=10%`), `glow`, `size 0.2-8` (giants reach further), `nametags on|off|hover`, `hearts on|off` under the names. `/npcx team color <team> <color>` picks the colour for all of it. Kept in saved armies.
- **The fallen stay lying:** `/npcx army bodies on|off|<seconds>|clear`.
- **Clean screen:** `/npcx clean on|off` - no name tags on NPCs, no "left the game", no messages from guards.

## New in 0.10.0 - the elytra soldiers, overhauled
- **Guard duty in the air:** `/npcx army patrol` - elytra soldiers fly their rounds over an area: along the edge, now and then right across, some in pairs, each at his own height, looking about and down. One of them comes down on a tower, a roof or a hilltop from time to time, walks to the edge, looks round and jumps off again. Whoever sees an enemy blows a goat horn, the nearest ones go for him (3 per enemy), the rest stay on watch; afterwards they all go back on duty. `radius=60 height=25 attack=no rest=no pairs=yes|no`, `patrol stop`, `patrol info`. Soldiers without an elytra walk their round. They're still at it after a restart, and when they're brought back with `respawn`.
- **New ways to attack from the air** (`/npcx army airstyle mix|land|pass|mace|bow`, mix = everyone by his kit and mood): down beside the enemy; low and fast past him with sword or spear, up, round and again; out of the sky with a mace (wings folded at the last moment); or circling above him with the bow. In a fight on the ground some of them fly up again for another attack.
- **Dogfights:** `/npcx army dogfight <enemy> [seconds=60]` - the elytra soldiers of both sides hunt each other in the air with bows and swords, break away when someone is on their tail, and sometimes tumble when they're hit.
- **Air raids:** `/npcx army airraid <enemy> with=tnt|wind|potions|arrows|fireworks runs=2` - in formation over the enemy. No block damage unless you say `blocks=yes`, and never against their own side.
- **Formations:** `/npcx army fly v|arrow|line|diamond|heart|star|...` round and round an area; `/npcx army flyby` over your head (`from=front|behind|left|right`, `passes=3`); `/npcx army flyby text=GG` writes a word across the sky.
- **Escort:** `/npcx army escort [player]` - a ring over your head while you walk, a V at your wings when you fly (elytra or creative). Whoever attacks you gets some of them on his head.
- **Air show:** `/npcx army airshow` - V, wheel, helix, two lines through each other, heart, tornado, a burst with fireworks, and at the end they land in a line in front of you and bow. Single figures: `/npcx army airshow heart tornado`.
- **Smoke trails:** `/npcx army trail team|rainbow|red|..|off`.
- They lean into turns, pull up before they touch the ground, dive much faster, jump off towers and cliffs instead of burning a rocket, and go down on one knee after a hard landing.
- Teams have a colour now (the one in their name, or one nobody else has).
- Soldiers who have a mace and nothing else fight with it.

## New in 0.9.31
- **How often they go for a head web:** `/npcx army headweb 0-100` (percent; `off` = never, `100` = every time they can, whatever their skill), `headweb` shows it.
- **Death chamber on or off:** `/npcx army deathchamber on|off` (or 0-100 for how often), and the same for the lid over a hole: `/npcx army torturechamber on|off`.
- All three go for everybody and are saved in config.yml (`combat.headweb*`, `combat.chamber*`, `combat.torture-chamber*`). With `team=<name>` or `army=<name>` only for those soldiers; saved armies keep it. `default` = as usual again. `/npcx army info <name>` shows them.
- Riders and soldiers on foot plan their way round ponds, pits, trunks and low branches instead of running to and fro in front of them. Horses get out of the water over a bank one block high, keep off the edge of pits, and look where a jump ends. Whoever still gets into a cave under the march is back with the others after eight seconds.
- `selected` works wherever `team=`, `army=` and `all` do. Saved armies also keep `nodeaggro`.
- Fixed: a rider who fell into deep water and got back on his horse stayed where he was for good.
- Fixed: `/npcx army respawn` within a second of somebody's death said it had brought him back, but he wasn't there.
- No more "Attempt to teleport removed player" lines in the console when riders are spawned, killed or removed.

## New in 0.9.30
- **Line-up and attack.** `/npcx army lineup [here|<x y z>] [size=] [width=] [rows=] [spacing=2] [gap=2.5] [face=front|me|<enemy>] [team=|army=|all]`: the soldiers stand in ranks behind you, looking where you look (you lead them), and hold. `face=me`: in front of you, looking at you. Change it while they stand there: `/npcx army lineup width 20`, `size 60`, `rows 3`, `spacing 2.5`, `gap 3`, `face red`; `lineup info`, `lineup stop`. Someone attacked in line defends himself and falls in again.
- `/npcx army attack [<enemy team|army|player>|me] [team=|army=|all]`: the ranks charge one after the other, everyone at the enemy opposite him. The same command sends the vultures down.
- **Vultures.** `/npcx army vultures <enemy> [radius=18] [height=25] [team=]`: elytra soldiers circle over a group (and follow it) without attacking, until `/npcx army attack` - then most dive straight down, some pull up first or swing wide. `vultures stop` calls them back.
- **Elytra instead of pearls.** Elytra soldiers catch up with an enemy in the air, not with pearls (`elytra.instead-of-pearls`, `fight-distance`, `fight-cooldown-seconds`). While flying their heads follow the enemy, a little late and never perfectly. Everyone flies differently: height, line, bends, when they rocket, how they come down.
- Every elytra has Mending, Unbreaking III and Curse of Vanishing. A soldier whose account has a cape wears it on the elytra as well.
- **Horses.** `/npcx army spawn 50 red horse=yes` (or `horse=50%`, `horse=20`) and `/npcx army horse on|off [share=50%|count=20]`, `horse set`, `horse mount|dismount`, `horse info`, with `armor=none..netherite saddle=yes|no color= markings= kind=horse|skeleton|zombie|donkey|mule|camel speed= jump= health=`. Riders march, line up, follow, surround, retreat, wander and fight from the saddle (sword, or a spear at a gallop), jump fences, swim, go round what they can't pass, and get off where a horse can't go. Kept in saved armies and after restarts. Defaults: the `horse:` section in config.yml.
- **Head webs.** Hit against a wall, you get a cobweb where your head is about to be. The NPC has to look at the block it clicks, and places nothing it isn't really looking at. **Death chamber:** skilled NPCs then put blocks round the web, so you hang there and can only be hit. **Torture chamber:** someone in a one-block hole gets a lid. Settings: `combat.headweb*`, `combat.chamber*`. Blocks and webs disappear again.
- **Sprint-jumping** is now what the game does with a real player, tick for tick: same height, length, speed and rhythm. Walking and sprinting, too.
- Soldiers no longer keep a set distance from each other: they crowd in, come round the side, dart in. More of what they do is random (paths, pace, timing).
- Marches plan their way over the land: round pits, cliffs and lakes, across rivers; whoever gets stuck looks for a way round before he's teleported. Soldiers swim across water that is in the way, walk round trees, pillars and webs in a fight, and jump down from a roof or a treetop they'd be stuck on.
- Every army command takes `team=`, `army=` or `all` now, stopping included (`/npcx army march stop team=red`), and then only touches that group. Before, `army remove near 20 team=red` removed everyone nearby, and `army respawn team=red` found nobody.
- `/npcx team hostile <a> <b> on|off` (true/false still work). `me` works as a player's name in surround, attack, vultures, charge and fly. Sent at a team that isn't an enemy, you're told so (each soldier then only fights the one he was sent at).
- Lava: nobody is pushed or digs himself off a ledge into it any more, and whoever falls in swims to the nearest edge or pearls out.
- Fixed: an elytra soldier knocked off a tower didn't fly back up if his skin had loaded in between, or if he came down under a roof.
- Fixed: an error in the console when the server stopped in the middle of a fight.
- Fixed: blocks NPCs put down or dig away in a fight are always put right again - also when the last NPC is gone, when nobody was near before a restart, and when two of them used the same spot. A web or block of your own in that spot stays. They never take the place of a chest, barrel, sign, bed or door, and never use a water bucket in the Nether.

## New in 0.9.29
- **Soldier types.** `/npcx army spawn 100 red type=elytra` (or a mix: `type=elytra:40,normal:60`), and `/npcx army type <type> [team=|army=|all]` for soldiers you already have. `army-default-type` in config.yml sets what you get without `type=`. Types are kept in saved armies and after restarts.
- **Elytra soldiers** get an elytra and rockets by themselves (whatever their kit) and fly to anything more than 40 blocks away or on another level (a tower, a cliff): marches, charges, chasing enemies, retreats, surrounding, following. Chestplate on the ground, elytra only for flying: they swap when they take off and right after they land. They follow a leader who is flying: a loose swarm round and behind you, at your speed.
- An elytra soldier that falls or is knocked off something high opens its wings on the way down. If it was ordered up there, it flies back up.
- They don't fly in the Nether's caves (walls, lava and a roof everywhere) but walk there; on top of the Nether roof they fly. A soldier told to fly from under a roof walks outside first.
- `/npcx army fly circle [radius=40] [height=30] [seconds=0] [attack=yes|no]`, `fly here`, `fly <x y z>`, `fly <player>`, `fly land`. Circling soldiers go down on enemies they see.
- Settings: the `elytra:` section in config.yml.
- Fixed: `/npcx army follow <npc id>` stopped right away; a follow / surround order ended when the leader's skin loaded.
- Fixed: a soldier whose name or skin loaded at that moment, or whose land unloaded because you were too far away, dropped out of its march, follow or surround order for good. It carries on now. Only the dead leave.
- Fixed: soldiers walking through the Nether slid down vines or sprint-jumped into lava, and stood on magma blocks. A marching soldier who paces about without getting closer now counts as stuck too.
- Fixed: on rough land soldiers could be spawned inside a block, and march stragglers teleported into the air. Spawning over the void now says so instead of losing the army.

## New in 0.9.28
- A web cut with a sword plays the game's own cobweb break sound and particles. Only swords cut webs (no axes or shears). A web washed away by water is silent, as in vanilla.

## New in 0.9.27
- An NPC no longer gives up a chase (too far, lost sight, lost interest) while at least one teammate is still on someone. If its own enemy got away it helps with the teammate's. `combat.team-keeps-aggro`, `combat.team-aggro-range`.
- Very long chases are run in stretches of about 60 blocks.

## New in 0.9.26
- A web only protects the block it is in: NPCs leave the web that traps you and hit the part that sticks out. They only break a web when you are covered head to toe. Hits still never go through a web.
- Totems: after a pop there is a delay (`combat.retotem-min/max`), then the totem is taken in the main hand and swapped to the offhand, like pressing F.
- Webs broken by an NPC (sword or water) drop one string.
- NPCs pick up items they walk over while there is room in the inventory (`pickup-items`).

## New in 0.9.25
- Public API for other plugins: `dev.npclife.NPCLifeAPI` (team of a player or NPC, team members, NPC counts, create/delete teams, join/leave, enemies). Used by the LifeTeams add-on (in the `LifeTeams/` folder), which stops teammates - players and NPCs - from hurting each other.
- An NPC stops fighting someone the moment they join its team (before, it kept chasing them).
- No error on shutdown when Citizens is missing or failed to load.

## New in 0.9.24
- NPCs have to be looking at you to hit you (their look ray must hit your hitbox; a hit that isn't is cancelled) - `combat.look-leeway`.
- No shield while backing off or running away.
- In a river, lake or any pool of 4x4+ water, getting out comes first: they swim to the nearest dry land and climb out (`water-escape`).

## New in 0.9.23
- Webs are aimed where the target (player or NPC) will be when the web lands, read from how they've really been moving (reaction, turning and ping included); good NPCs correct at the last moment if you change direction.
- Water never goes on a web an enemy is stuck in (they break it with the blade instead), and water is never put in place of a web: it's emptied on top of or next to it, flows in and breaks it, then is picked back up.

## New in 0.9.22
- Webs like real players: in your path while they back off to heal, at your feet when you run, to stop your heal/escape, before they heal, and now and then in close exchanges (`combat.web-frequency`, `web-cooldown-min/max`, `web-exchange-chance`). They switch to the web, look at the spot, swing and place it (sometimes a double click), then switch back.
- Cheering only swings the main hand.

## New in 0.9.21
- Default skins are now caught pixel by pixel: all 9 built-in skins (Steve, Alex, Ari, Efe, Kai, Makena, Noor, Sunny, Zuri, wide + slim) and the old Steve/Alex, even when picked in the launcher (they look like normal uploads), plus invisible skins. Names already saved are re-checked in the background and soldiers wearing a default skin are renamed (auto-fix / `army refresh`).

## New in 0.9.20
- Updates keep everything: a new version backs up plugins/NPCLife to backups/<old version>_<date>/, adds new config settings without touching yours, keeps its own copy of every NPC's data (army-backup.yml, restored automatically if Citizens ever loads an NPC without it) and has Citizens save every 5 minutes and on shutdown.
- `army refresh [team=|army=|all] [names]`: bring existing soldiers up to date (kit + armor mix re-applied, fake/default/shared-skin names replaced; `names` = everyone new).
- `army names reroll [team=|army=|all]`, `army names fix [team=..]` (now also fixes skins two NPCs share).
- `army remove near <radius> [team|army] [count=<n>]`, `army remove selected`.
- `army info [team|army]`: soldiers, alive/dead, leader(s), kits, styles, skill, names.

## New in 0.9.19
- `army kit armormix <kit> iron:1-2 [netherite:0-1] | off`: each time the kit is put on, that many random armor pieces are swapped to that material (enchantments, trims, names kept).
- `army kit load <kit> [player] [mixed]` / `army kit load undo`: put a kit into a player's inventory (the old one is kept for undo).
- `army kit shulker <kit> [player] [color] [copies=n] [mixed]`: the kit packed into named shulker boxes.

## New in 0.9.18
- `army tp <here|player|x y z> [team=|army=|all] [near=<radius>] [count=<n>] [formation=keep|grid|circle|line] [spacing=2]`: teleport soldiers (keeps their shape by default; wandering soldiers take their wander area with them).
- `army select near <radius> [name] [count=<n>]`: select the closest n.

## New in 0.9.17
- Sprint-jumping: no delay between jumps - the NPC jumps the very tick it lands, like a player holding jump.
- Eating: NPCs eat the food they carry first (it's used up and really feeds them); conjured food only when they have none. In fights, ordinary food comes before golden apples, which are saved for absorption and real danger.

## New in 0.9.16
- `army nodeaggro on|off|default [team=|army=|all]` (and `combat.no-deaggro`): never back off to heal or give up a chase; they heal on the spot.
- Names: 30,000 real Java usernames ship with the plugin and are tried first (still checked against Mojang for a real, non-default skin); the generator uses more real-world styles. Pool target 1000.
- Skins: every verified skin is unique (accounts sharing the exact same skin are skipped), and no two NPCs in the world get the same skin.

## New in 0.9.15
- `army wander [team=|army=|all] [radius=20] [here] [busy=calm|normal|busy]` / `army wander stop`: soldiers go about their day in an area (stroll, visit each other, look around, the odd jog) and still fight enemies that turn up.
- Portals: NPCs never pick destinations near nether/end portals or gateways, stop and step back when about to walk into one (walking, marching, fighting), and any portal trip is cancelled (`npcs-use-portals: false`).

## New in 0.9.14
- Anti-float guard: an NPC still rising more than 1.6 blocks above the ground with nothing that launched it (wind charge, lunge, hit/explosion, levitation, elytra...) has the upward motion cancelled and falls straight back (`float-guard-height`). Each catch is written to the fight log as FLOAT.

## New in 0.9.13
- Fixed NPCs climbing into the air and dropping: jumps now need real contact with a block under the feet (isOnGround() could stay true in mid-air for Citizens NPCs, so they chained jumps off nothing).

## New in 0.9.12
- Saved armies: `army save <name> [team=|army=|all]`, `army load <name> [here|original] [team=] [army=] [formation=saved|grid|circle|line] [dupes]`, `army saves`, `army deletesave <name>`. Keeps names, exact skins, skill, style, kit, combat mode, team/army, leader and formation (plugins/NPCLife/armies/).

## New in 0.9.11
- Sprint-jumping works like a player holding sprint + jump: a jump the moment it lands, with vanilla's sprint-jump boost (marching, surround/follow, retreat, chasing, the sprintjump command).

## New in 0.9.10
- Tighter, rounder surround rings (`messiness` 0.2, `spacing` 1.7). Change them in game: `army surround set <setting> <value>`, `army surround settings`, `army surround reset` (same for `follow`). Rings that are up re-form right away. Old spread-out values in config.yml are replaced automatically.

## New in 0.9.9
- Soldier names come only from real accounts that wear a real (non-default) skin: every account is checked on Mojang's session server and default skins are skipped. The signed skin is cached (verified-skins.txt) and applied directly. `army names fix` renames soldiers that have a default skin / fake name; idle ones are fixed automatically.
- Marching: `style=coordinated|normal|scattered` and new formations: file, double, wide, staggered, vee, echelon, diamond, square, ring, scatter, `random` (`army march formations`).
- Calmer heads: slower, smoother turns, fewer glances and fidgets, no flicking when turning to run (`head-turn-speed`).

## New in 0.9.8
- `army surround ... size=<blocks>` and `army surround size <blocks|auto>` (saved): ring size is configurable (`surround:` in config.yml).
- Surround rings stay where they formed - the leader can walk out and nobody reacts.
- `army follow [me|player|npcId] [team=|army=|all] [size=]` / `follow stop` / `follow size`: the army rings round its leader and comes along (no attacking). With no team/army given, it takes every team/army you lead.
- `army retreat [team=|army=|all] [from=<enemy>] [distance=40]` / `retreat stop`: run away from the enemy, mostly sprint-jumping, some throw one pearl. They stay calm for `retreat.calm-seconds` after.
- Soldiers in a ring/follow eat one at a time with random gaps.
- Any NPC boxed in a hole climbs out: pillars up, digs a staircase, wind-charges or (last resort) pearls out (`escape:` in config).
- Webbed / bubbled opponents: NPCs break the bottom web with their blade or water it, then hit (`combat.unweb-water-chance`).
- Mid-air freeze watchdog: an NPC hanging in the air is let down with vanilla-like gravity.
- Leaving after death shows the yellow "<name> left the game" message (`leave-message`).

## New in 0.9.7
* NPC splash potions: quieter throw (`combat.potion-throw-volume`, 0.2) and a louder glass break when it lands (`combat.potion-break-volume`, 1.6).
* `/npcx army march <route> speed=sprintjump` (or the flag `sprintjump`): the whole army sprint-jumps along the route.
* A march no longer ends when the column's centre reaches the last point: it keeps going until every soldier is at its spot there.
* No hits through cobwebs: nobody can be hit while standing in a web (feet or head), from inside a web, or with a web anywhere in between.
  NPCs don't even swing then. (Stun webs are off, since a webbed target can't be hit.)

## New in 0.9.6 - surround, leaders, real names
* `/npcx army leader set <team|army> <player|npcId|me>` - ONE leader per team/army (setting a new one replaces the old). `leader clear|list`.
* `/npcx army surround <enemyTeam|enemyArmy|player> [team=|army=|all]` - soldiers gather round that side's leader in a loose ring and do NOT attack.
  The ring is never perfect (uneven gaps, different distances, a few stand out of line, it slowly shifts), never closer than ~4.5 blocks,
  becomes 2-3 loose rings for big armies, follows the leader, and re-randomizes whenever a soldier falls. `army surround stop` breaks it.
* Soldier names now come from REAL Minecraft accounts: candidates (names.txt first, then generated) are checked against Mojang's account lookup in the
  background; only existing accounts are used (with their skins) and cached in `verified-names.txt`. `/npcx army names` shows the pool.
* Travelling soldiers mostly sprint-jump (marching catch-up, surrounding, crowds, chasing); chasing conserves pearls (`combat.pursuit-run-distance` 30).
* Fewer retreats from trades for mid-skill soldiers; spawn `formation=circle` is imperfect.
* `/npcx army leavechance [0-100]` shows/sets the chance a killed NPC leaves the game 1 s after dying (saved to config.yml).

## New in 0.9.5 - chasing
* One decision per chase. Closer than `combat.pursuit-run-distance` (22 blocks): it runs, sprinting and sprint-jumping, no pearl - unless it is
  hard-aggroing (punishing a heal, pressing after its own totem pop, or under `/npcx army charge`). Further away (or hard-aggroing): it decides whether
  to pearl (distance + its own pearl habit). If it pearls it throws exactly ONE pearl for that chase; if not, it sprint-jumps the whole way.
  The chase resets once it is back in melee range. The fight log shows each decision as `CHASE ... -> pearl once` or `-> run (sprint-jump)`.

## New in 0.9.4 - fixes from the first fight log
* No more axe/sword double hits 2-3 ticks apart. Vanilla resets the attack cooldown when the held item changes, so every swap now costs a full cooldown -
  the old swapping made almost every hit uncharged (low damage). The axe is only pulled out for a raised shield.
* Never ignores someone who is hitting it: getting hit clears "gave up on you", and with no target it fights back at once. It no longer drops the target
  after pearling away to heal.
* De-aggro order: gap first (pearl / wind / lunge), then eat - never eats while a throw is underway or throws while eating. If it can make a gap it does so
  immediately instead of going in for one more hit.
* No shield raise when its own weapon is charged and the opponent is in reach (it hits instead).
* Never eats or mends with an enemy within 8 blocks, even without a target.

## New in 0.9.3
* No "stun" (shield double-click): after an axe hits a raised shield, the next hit waits for a normal cooldown and no swap-hit happens for 0.5 s.
* Never walks backwards while looking at the opponent: moving away always means facing away (no glancing back); too close = strafe; no S-taps.
* Simulated ping (`combat.ping-ms`, default 20): swings and perception arrive late by that much on average (a tick is 50 ms, so at 20 ms ~40% are one tick late).
* De-aggro: the disengage starts from up to 9 blocks, and high tiers always pearl/wind/lunge out when they de-aggro.
* Fight recorder: `/npcx combat log on` (selected NPCs) writes every state change, swing (hit/miss/crit), hit taken, heal, pearl, wind charge, shield and
  a once-a-second status line to `plugins/NPCLife/fightlogs/`. `/npcx combat log off` closes it.

## New in 0.9.2 - exchanges, spacing, staying healthy
* No more backpedalling into free hits: to make space they turn and sprint away (glancing back now and then); cornered, they trade instead.
  High tiers no longer S-tap after every hit, and strafe out of "too close" instead of walking back.
* Wind charges only in the air, to open a gap (jump first, blast just below/toward the enemy). No ground or offensive wind charges.
* Exchanges: experts crit-chain ~95% of swings (apex every swing), shorter wait for the falling crit, no reaction delay when the opponent re-enters reach
  mid-combo, hold the combo from the first hit and sprint straight back in to re-hit. Hit selecting is rarer and never mid-exchange.
* Staying healthy (vanilla rules): eating really adds hunger/saturation (gapple 4 / 9.6). Between exchanges they gapple absorption back when it is gone,
  gapple for saturation when hurt and fast regen is off, eat ordinary food under 18 hunger, and don't waste apples while fast regen (20 hunger + saturation,
  1 HP / 0.5 s) is healing them. If your server doesn't regenerate NPCs naturally, the plugin applies vanilla's regen rules itself (`combat.simulate-natural-regen`).

## New in 0.9.1
* Throw sounds now match vanilla exactly (volume 0.5, pitch 0.4 / (random * 0.4 + 0.8)): splash potions, XP bottles, and now also ender pearls and wind charges
  (which were silent). Bows play the vanilla release sound; drinking uses vanilla's pitch.
* The 1 in 3 chance to leave the game 1 second after dying (`death-leave-chance`) now applies to every NPC with NPCLife, not only army NPCs.

## New in 0.9.0 - high-tier PvP (skill 75+, everything for apex)
Based on how HT1/HT2 players (MCTiers / PvPTiers: Sword, Axe, NethPot, SMP) fight:
* Hit selecting: at the edge of reach, with the opponent's weapon charged, they let the opponent swing first, then hit back.
* Punish crit (p-crit): after being hit, the knockback lifts them - they crit on the way down. Jump-reset crits follow from it.
* No-KB crit: after landing a crit they keep walking into the opponent for the follow-up instead of backing off.
* Crit deflection: answer an incoming crit with an immediate sprint hit (instead of jump-resetting it).
* Shield reading: they expect a shield after landing a 2-hit combo and when the opponent's shield disable is about to run out, and have the axe ready;
  axe -> sword stun: after the axe disables a shield they swap straight back to the sword and hit again. They block after taking a 2-hit combo themselves,
  but never against an axe.
* Healing discipline: heal around 6 hearts, only when the opponent can't hit back (far enough - a splash potion needs less gap than a gapple -, healing,
  webbed or shield-disabled); close with the weapon ready, they sprint-hit once to knock the opponent away first. No wasted Instant Health II on a scratch.
  Splash potions are thrown where they will be while moving.
* Aggro: an opponent who is eating, drinking or potting gets punished immediately. After their own totem pop, high tiers aggro (Regeneration II + Absorption)
  unless they are low on food too. Toteming: experts re-equip a totem within a few ticks, apex in 1-3.
* Refilling: with mending armor damaged and nobody on them for 4 s, they throw bottles o' enchanting at their feet (repairs directly if the XP misses the NPC).

## New in 0.8.x
* Crowds: `/npcx army speech 30 spread=sparse|normal|dense|<blocks>` walks the crowd out into spread-out spots in front of you before it cheers;
  `/npcx army speech density dense` changes the crowd live; `/npcx army spread <density>` just spreads the army out around you.
  Every spot must have solid floor, a free 3x3x3 of air around the NPC, and no water/lava in, under or near it. `army spawn` uses the same rule.
* Charge: `/npcx army charge <enemyTeam|enemyArmy|player> [team=<yours>|army=<yours>]` - the enemy can be a team, an army label (army= at spawn)
  or a player. Each NPC picks one of the nearest few enemies, so the army fans out; most sprint-jump on the way.
* Fighting NPCs spread out further. If direct movement doesn't move an NPC on your build it falls back to the pathfinder by itself; idle pathing speed no longer
  overrides combat speed. `/npcx combat why` prints a checklist of everything that has to be true for an NPC to fight.
* Water: sprint-swim pose, water drag, depth strider, breath meter with respiration. No crits in water, swimmers are harder to hit. Pros (60+) fight from the shore
  when the enemy is in the water and swim at the surface when they must; beginners flail around.
* APEX tier (skill 0.97+, e.g. `army skill set 100` or `mix=0/0/0/100`): 2-tick reactions, perfect aim with target leading, never swings out of reach so every swing
  connects (a shield can still block it), crit-chains every swing, every technique unlocked, perfect clutches/throws/shots.
* A killed army NPC has a 1 in 3 chance to leave the game exactly 1 second later (`death-leave-chance`).

## New in 0.7.0
* Potions (only in combat or when an enemy is within `combat.pot-range`): splash potions first (thrown at their own feet after looking down, with throw sound and arm swing),
  drinkable ones when the splash potions run out (looks down, swings, drink sound). Works while walking. Potted up because an enemy came near: engages it right after.
  When an enemy approaches the army, everyone pots within about a second of each other - never on the same tick.
* Spears always have Lunge (a jab throws the user forward). Skill 70+: lunge swap to disengage, and swap to whichever weapon is already charged.
  30 and below don't attribute swap: they wait for the cooldown.
* Sprint-jumping when charging/chasing: before EVERY jump it re-checks that the NPC is sprinting, has been on the ground a few ticks and is really moving at sprint speed.
* Sight range 150 blocks (`combat.view-distance`), higher chase limits, wider spacing.

## New in 0.6.0 - combat polish
* Shield: while it is up an NPC can only move (slowed, `combat.shield-speed`); a disabled shield (axe hit) cannot be raised until its 5 s cooldown ends.
  The offhand holds the shield; the totem replaces it below `combat.totem-below` (40%) health.
* Webs: placed only where a block can hold them (never in mid-air), only after looking at the spot; no melee hit passes through a web, trapdoor or block.
  Cutting a web means equipping a blade, looking at it and visibly swinging. Water on a web / on the ground below: it must be looking at the block first.
* Healing (Java facts: gapple = Regen II 5 s + Absorption I; enchanted = Regen II 20 s + Absorption IV + Resistance; 1.6 s to eat): pros keep enchanted apples
  for emergencies, use instant potions for quick 4 HP, top absorption up before fights and get back to fighting fast; beginners grab the strongest item and sometimes
  panic-eat in melee. After 4 s without being hit NPCs eat golden apples until full health, and drink every useful potion they lack the effect of, one at a time.
  Once an NPC starts eating it always finishes, even while being hit.
* No endless backing up: low-health NPCs open a gap with an ender pearl or a wind charge (up or back), otherwise they fight on defensively.
  Each NPC has its own habits (how much it likes pearls, wind charges, webs, potions, ice) and its own pathing line, so no two behave alike.
* Pro techniques (skill 0.55+): W-tap, S-tap, jump reset, crit chains (hop every swing, hit on the way down), combos (stay on the target), L-R strafing,
  hit selecting, stun web + crit web, wind-charge crit combo.
* Whole team reacts: when one NPC meets or is hit by a hostile, EVERY teammate within `combat.alert-radius` goes after it. When the enemy is airborne most
  of the team keeps its distance and guards with shields instead of standing under it.
* Chasing: sprint-jumping, ~60% chance to lay ice (then any solid block) under their feet for speed (temporary, restored later), pearls beyond 30 blocks.
* Swimming with a breath meter (respiration respected): they decide when to surface by depth, air left, health and whether a kill is close.
* Trapped in a hole/cave: wind charge or pearl out. Pathing avoids lava, cliffs, the void and caves (unless the fight is down there).
* Soldiers (army NPCs) ignore the "return to where you were created" rule. A killed army NPC has a 1/3 chance (`death-leave-chance`) to leave the game 1 s later.
* `/npcx army spawn ... army=legion` labels batches; `/npcx army select legion` (or no name = every army NPC) selects the whole army at once.

## New in 0.5.0 - PvP combat AI, marching, speeches
Setup: `/npcx team create red`, `team create blue`, `team add red me`, `team hostile red blue`, then
`/npcx army spawn 30 blue kit=knight`. Army NPCs fight automatically (combat.army-default). Other NPCs: `/npcx combat on`.
First run `/npcx combat selftest` - it tells you which Paper/Citizens features this server build really supports.

What fights like what (skill 0..1, set by `mix=` at spawn or `/npcx army skill set <0-100>`):

| | Beginner (0.10-0.35) | Average (0.40-0.65) | Expert (0.75-0.98) |
|---|---|---|---|
| Mistake rate (misses, mistimed swings, bad throws) | ~30% down to ~18% | ~15% down to ~7% | ~4% down to 1% |
| Reaction time | ~0.7 s | ~0.4 s | ~0.15 s |
| Techniques unlocked | basic melee, strafing, shield | + W-tap, knockback management, jump-crits, axe vs shields, cobwebs | + wind charges, pearl pursuit, bridging, everything |
| Water-bucket clutch | tries ~60%, often mistimed | tries ~75% | tries ~90%, rarely misses |
| Totem/offhand, healing | sometimes forgets / heals late | mostly right | right and early |

Styles: aggressive, defensive, cowardly, confident, tactical, unpredictable (changes mind every few seconds).
Tune everything in config.yml under `combat:`. `/npcx combat info` shows state, target, confidence, items and the mistake rate.

Fighting: aim eases toward the target with reaction delay and drifting error; a hit only lands if the head really points at the
hitbox and it is within reach. Strafing with hesitation, spacing by weapon (sword/axe/spear/bow), sprint-reset, backing off after a hit,
shields (raise on the opponent's swing, ~80% airborne reaction, hold in bursts, axes disable them for 5 s), healing (golden apples,
healing potions, only after creating space), totems (offhand management, reaction to a pop), cobwebs (placed on enemies, escape with
water or by cutting), ender pearls (keep up with runners, escape), wind charges (escape, knock off edges, reach ledges), water clutch,
bridging gaps, give-up / hold / chase decisions per NPC, no dogpiling (attack tokens, own angle around the target, spacing).
Blocks NPCs place (webs, bridges) vanish after `combat.cleanup-seconds`.

Marching:
    /npcx army route create front ; stand at a point: /npcx army route add front   (repeat)
    /npcx army march front loop formation=wedge spacing=2 speed=jog     (selected NPCs; or team=blue / all)
    /npcx army march 120 70 -300        or   /npcx army march here
    /npcx army march pause|resume|stop|status
Formations: column, line, wedge, blob, box. The column waits for stragglers, NPCs have their own pace and a wandering slot offset,
and fighting takes priority. The army's home moves to where it stops (add keephome to keep the old one).

Speech: stand in front of them and run `/npcx army speech 30 intensity=high` (radius=40, team=..., or select NPCs first).
Everyone turns to you after a different delay and jumps, swings at the air and waves at their own rhythm; `army speech stop` ends it.

## New in 0.4.0 - army tools + teams (combat AI comes in the next stages)
    /npcx team create red            /npcx team create blue
    /npcx team add red me            (puts YOU in team red)
    /npcx team hostile red blue      (red and blue are enemies)
    /npcx army kit save knight       (copies your armor, hotbar, offhand and inventory)
    /npcx army spawn 50 blue kit=knight mix=20/50/30 formation=grid
    /npcx army select                (selects the whole army; every /npcx command then applies to all of them)
    /npcx army respawn               (brings back every dead army NPC with its kit)
Weighted kits: kit=knight:60,archer:40.  Names come from plugins/NPCLife/names.txt (one username per line; those NPCs also get that
player's skin), then generated names. Skill (beginner/average/expert) and a combat style are stored on every NPC for the combat stages.

## New in 0.3.0
* Interaction is limited to: barrels, chests, copper chests, ender chests, shulker boxes (lid opens/closes) and hoppers,
  brewing stands, anvils, crafting/smithing tables, looms, furnaces, smokers, blast furnaces, enchanting tables (look + arm swing).
* `shopkeeper`: much calmer (rare crouches, no jumping), opens containers far more often (`work-bias`).
* `customer` (`/npcx behavior set customer`): roams within 40 blocks, finds shopkeepers and walks to the side of the shopkeeper
  with the most air blocks; if no side works it browses near the shop. Action: `browse`.
* `/npcx sprintjump`: jumps only while actually sprinting, one hop per ~1 s.
* Unlimited food for EVERY player NPC (also existing ones): hungry NPCs swap bread/steak/carrot/golden carrot into the main hand,
  eat for 40 ticks (the flag `/npc useitem` sets), then swap back. Walking continues at 20% speed (navigation speed, no potion
  effect, so no swirl particles); 60% of meals include continuous hopping. `/npcx eat` forces it. Config: auto-eat, eat-below,
  hunger-rate, eat-speed-multiplier, eat-jump-chance.
* NPCs already using `/npcx behavior set shopkeeper` keep their old saved numbers: run the command again to pick up the new ones.

## New in 0.2.0
    /npcx sprintjump [on|off]        sprint + jump continuously while travelling around
    /npcx sneak spam [sec]           ~3 crouches/second, looking at the nearest player
    /npcx behavior set shopkeeper    stands mostly still, small random head moves/crouches, GREET = crouch-bows at
                                     nearby players, uses chests/crafting tables/furnaces/anvils etc. (radius 6)
    /npcx use continuous|once|stop   hold right-click on the held item (eat/drink/shield/bow pose); /npcx hold <item> first
    /npcx group set <name>|clear|list   group members seek each other out (approach/follow/stop beside)
    /npcx wander home <blocks|off|default>

Block interaction now keeps the NPC staring at the block until it has closed/restored it again.

Return-home rule (all NPCs, also pre-existing ones): more than `return-distance` (40) blocks from the spawn point for
`return-wait-seconds` (20) -> walks back in hops; not back after `return-timeout-seconds` (120) -> teleported.
Pre-existing NPCs get the trait at startup; their "spawn point" is where they stand when the plugin first sees them
(Citizens doesn't record the original spawn spot). Because of this rule, autonomous wandering is clamped to
min(wander radius, return distance - 1); raise it with `/npcx wander home 100` or turn it off with `home off`.

## Sequences (routines / recorder)
    /npcx sequence record intro      (you walk/look/jump/sneak/sprint/swing/switch items)  then  /npcx sequence save
    /npcx sequence play intro loop combine     ('combine' keeps autonomous behaviour running alongside)
    /npcx sequence create shop ; /npcx sequence add shop WAIT 3-8 ; ... ; /npcx sequence stop
Steps (also editable in plugins/NPCLife/sequences.yml; `#` = comment, `?NN` = NN% chance, `IFNEAR` = only if a player is near):
    WAIT 2-5 | WALK dx dy dz (relative to where play started) | WALKABS x y z | LOOK yaw pitch | LOOKAT x y z | LOOKPLAYER |
    LOOKFREE | JUMP | HOP sec | SPRINT on/off | SNEAK on/off | SPAM sec | SWING | WAVE | INTERACT | HOLD ITEM | USE on/off
Example village routine: WAIT 5-20 / LOOK 90 0 / ?50 JUMP / WALK 8 0 3 / INTERACT / WAIT 2-4 / WALK 0 0 0
Sequences persist per NPC and resume after restart. Return-home is paused while a sequence plays.

## Honest status / limits
Not implemented: item drop/pickup and inventory-GUI moves (Citizens NPCs have no real client/GUI), strafe/walk-backwards,
formation movement. Crafting tables/furnaces etc. are look + arm swing only, no real GUI.

Things that depend on Citizens internals and may need a tweak per Citizens build:
* head-only rotation while walking (uses Citizens' NMS.setHeadYaw via reflection; `/npcx debug` reports availability),
* sneak (Citizens' SneakTrait) and sprint flag visibility,
* jumping via velocity (Citizens' own pathfinder also auto-jumps up blocks).

Interactions: doors/trapdoors/gates/levers/buttons are changed by setting block state (and restored afterwards);
chest/barrel lids are cosmetic. These do NOT fire PlayerInteractEvent, so protection plugins won't see them, and
no items are moved. Set `modify-world: false` in config.yml to disable the block-state changes.
