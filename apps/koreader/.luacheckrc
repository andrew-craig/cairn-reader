-- Follows KOReader's own .luacheckrc.
std = "luajit"
unused_args = false
-- ignore implicit self
self = false
read_globals = { "G_reader_settings" }

files["spec"].std = "+busted"
