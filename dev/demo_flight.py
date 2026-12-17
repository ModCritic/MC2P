"""A chase-camera demo of flight, flight in water and gliding, for review videos (python3 -I dev/demo_flight.py while
recording the game window). A repeating command block under the platform teleports the dev player (the camera)
behind the mannequin every tick, facing it. Hide the HUD with F1 first. Flight needs the local player in creative."""
import os, sys, time
_dev = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, _dev); sys.path.insert(0, os.path.join(_dev, 'tests'))
from test_flight import *
from test_adv_phase0 import it

U = b('/status', {})['uuid']
CB = '-105 110 -41'


def chase(offset):
    """The camera rides behind the mannequin at ^x ^y ^z of its own facing, looking at its eyes."""
    d('setblock %s air' % CB, 0.1)
    cmd = 'execute as @p at %s run tp @s %s facing entity %s eyes' % (U, offset, U)
    d('setblock %s repeating_command_block{auto:1b,Command:"%s"}' % (CB, cmd), 0.4)


def stop_chase():
    d('setblock %s air' % CB, 0.2)


kit = ','.join([it(38, 'elytra'), it(1, 'firework_rocket', 16, ',components:{"minecraft:fireworks":{flight_duration:1}}')])
stage(kit)
d('gamerule command_blocks_work true', 0.1)
d('gamerule command_block_output false', 0.1)
d('gamemode creative @s', 0.4)
d('time set noon', 0.2)
try:
    # Scene 1: flying over the platform.
    chase('^2 ^1.5 ^-6')
    time.sleep(1.5)
    act('[fly]')
    act('[up] 3')
    act('[forward] 8 + [up] 2')
    act('[left] 5')
    act('[forwardRun] 1s')
    time.sleep(1.0)
    d('tp {m} -105.5 128 -41.5 180 0', 0.8)
    act('[land]')
    time.sleep(1.0)

    # Scene 2: flying in water at swimming speed.
    stop_chase()
    d('fill -108 115 -56 -103 120 -42 stone', 0.2)
    d('fill -107 116 -55 -104 120 -43 water', 0.5)
    d('tp {m} -105.5 117 -43.5 180 0', 1.0)
    act('[face north] + [pitch] 0')
    chase('^1.2 ^1.2 ^-3.5')
    time.sleep(1.2)
    act('[fly]')
    act('[forward] 3s')
    act('[up] 4')
    act('[forward] 3')
    act('[land]')
    time.sleep(0.8)
    stop_chase()
    d('fill -108 115 -56 -103 119 -42 air', 0.2)
    d('fill -108 120 -56 -103 120 -42 stone', 0.2)

    # Scene 3: a glide, then a rocket boost.
    d('data merge entity {m} {Invulnerable:1b}', 0.1)
    d('tp {m} -105.5 150 -20.5 180 5', 0.2)
    act('[face north] + [pitch] 5')
    chase('^1.5 ^1 ^-5')
    d('tp {m} -105.5 152 -12.5', 0.35)
    act('[glide]')
    time.sleep(2.0)
    act('[slot] 2, [use]')
    time.sleep(2.5)
    stop_chase()
    d('tp {m} -105.5 122 -41.5', 1.0)
    d('data merge entity {m} {Invulnerable:0b}', 0.1)
finally:
    stop_chase()
    d('gamerule command_blocks_work true', 0.1)  # as the world had it
    d('gamemode spectator @s', 0.3)
    d('tp @s -101.5 123 -29.5', 0.3)
    home()
print('scenes done')
