local InfoMessage = require("ui/widget/infomessage")
local UIManager = require("ui/uimanager")
local WidgetContainer = require("ui/widget/container/widgetcontainer")
local _ = require("gettext")

local Cairn = WidgetContainer:extend{
    name = "cairn",
}

function Cairn:init()
    self.ui.menu:registerToMainMenu(self)
end

function Cairn:addToMainMenu(menu_items)
    menu_items.cairn = {
        text = _("Cairn"),
        sorting_hint = "tools",
        callback = function()
            -- KOReader copies the fields of _meta.lua onto the plugin.
            UIManager:show(InfoMessage:new{ text = self.description })
        end,
    }
end

return Cairn
