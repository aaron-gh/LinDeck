-- SandFly script: while LinDeck is in front, SandFly passes every key, as
-- Turn SandFly keyboard input on or off does. LinDeck Keyboard then sends the
-- keys to the Linux session and SandFly runs none of its own shortcuts on them.
-- Ctrl alone reaches LinDeck too, since SandFly keyboard input is off.
--
-- Install: copy to the phone, then SandFly settings > Scripts > Import script.
-- SandFly's Turn SandFly keyboard input on or off shortcut ends the passing
-- until LinDeck comes to the front again.

local manifest = {
  id = 'io.github.aaron_gh.lindeck.pass-keys',
  name = 'LinDeck: pass all keys',
  author = 'Aaron Hewitt',
  version = '1',
  minApiVersion = 3,
  testedApiVersion = 8,
  apps = { 'io.github.aaron_gh.lindeck' },
  permissions = { 'input', 'speech' },
}

sf.keys.passAll()
sf.speak('SandFly keys off')
