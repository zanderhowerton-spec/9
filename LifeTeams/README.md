# LifeTeams

Teams for players **and** NPCLife NPCs. If you're on the same team as an NPC (or another player), you can't hurt them, and they can't hurt you.

The teams are NPCLife's own teams, the same ones as `/npcx team ...` and `/npcx army spawn <count> <team>`. Join team `red` here and every NPC NPCLife put in `red` is your teammate.

## Install
1. Put `NPCLife-0.9.25.jar` (or newer; LifeTeams needs its API) and `LifeTeams-1.0.0.jar` in `plugins/`, next to Citizens.
2. Restart the server.

## What's blocked between teammates
- Melee hits and sweeps
- Arrows, tridents, snowballs, wind charges, fireballs and firework rockets
- Harmful splash and lingering potions. Healing and other good potions still work on teammates.
- Fire aspect and flame arrows
- TNT lit by a teammate
- Pets: tamed wolves, cats and parrots belong to their owner's team
- Hooking and pulling with a fishing rod

This applies between players and NPCs in every direction. Each one can be switched off in `config.yml`. When you hit a teammate, the action bar says "<name> is on your team".

## Commands (`/teams`, alias `/lteams`)
| Command | Who | What it does |
|---|---|---|
| `/teams list` | everyone | every team: players, NPCs alive, enemies |
| `/teams info [team]` | everyone | owner, players (online in green), NPCs, enemies |
| `/teams create <name>` | everyone | make a team; you own it |
| `/teams invite <player>` | owner | invite someone (they get a clickable [Join]) |
| `/teams join <team>` | everyone | join a team you were invited to, or an open one |
| `/teams leave` | everyone | leave; ownership passes to another member |
| `/teams kick <player>` | owner | remove someone |
| `/teams open` / `close` | owner | anyone can join, or invite only |
| `/teams owner <player>` | owner | hand the team over |
| `/teams disband` | owner | delete the team (only admins can delete a team that has NPCs) |
| `/teams add <player> <team>` / `remove <player>` | admin | put anyone on a team, or take them off |
| `/teams enemy <teamA> <teamB> [on\|off]` | admin | enemy teams' NPCs fight each other and the other side's players |
| `/teams disband <team> confirm` | admin | delete any team, even one with NPCs |
| `/teams bypass` | admin | lets you hit your own teammates (for testing); run again to turn it off |
| `/teams reload` | admin | reload config.yml |

Permissions: `lifeteams.use` and `lifeteams.create` (everyone), `lifeteams.admin` (ops).

Admins can open, close, invite to or hand over any team by adding its name, for example `/teams open red`.

## Build
From the folder above (NPCLife): `mvn install`, then in this folder: `mvn package`, which makes `target/LifeTeams-1.0.0.jar`.
