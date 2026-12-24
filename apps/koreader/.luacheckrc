-- Follows KOReader's own .luacheckrc.
std = "luajit"
unused_args = false
-- ignore implicit self
self = false

files["spec"].std = "+busted"
