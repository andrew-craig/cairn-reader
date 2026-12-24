local BD = require("ui/bidi")
local DataStorage = require("datastorage")
local Dispatcher = require("dispatcher")
local Event = require("ui/event")
local InfoMessage = require("ui/widget/infomessage")
local InputDialog = require("ui/widget/inputdialog")
local MultiInputDialog = require("ui/widget/multiinputdialog")
local NetworkMgr = require("ui/network/manager")
local Notification = require("ui/widget/notification")
local SpinWidget = require("ui/widget/spinwidget")
local Trapper = require("ui/trapper")
local UIManager = require("ui/uimanager")
local WidgetContainer = require("ui/widget/container/widgetcontainer")
local ffiUtil = require("ffi/util")
local filemanagerutil = require("apps/filemanager/filemanagerutil")
local logger = require("logger")
local util = require("util")
local _ = require("gettext")
local T = ffiUtil.template

local Api = require("cairn_api")
local Device = require("cairn_device")
local Store = require("cairn_store")
local Sync = require("cairn_sync")

local MAX_LISTED_FAILURES = 5

local settings_file = DataStorage:getSettingsDir() .. "/cairn.lua"
-- KOReader creates the plugin once for the file browser and once per open book. They share one store and API.
local store = Store:new(settings_file)
local api = Api:new(store)
local syncing = false

local Cairn = WidgetContainer:extend{
    name = "cairn",
    settings_file = settings_file, -- lets KOReader's plugin manager delete the settings
}

local function showMessage(text)
    UIManager:show(InfoMessage:new{ text = text })
end

--- Unlike Notification:notify, shows whatever the user's notification settings are: nothing else confirms the change.
local function showNotification(text)
    UIManager:show(Notification:new{ text = text })
end

local function describeError(err)
    if err.kind == "session" then
        return _("Your session has expired. Sign in again to sync. Your downloaded articles are still here.")
    elseif err.kind == "network" then
        return _("Could not reach Cairn.")
    elseif err.kind == "file" then
        return _("Could not write to the device. Check that it has free space.")
    end
    return T(_("Cairn replied with an error (%1)."), err.code)
end

local function warnIfUnsaved()
    if store.unsaved then showMessage(describeError({ kind = "file" })) end
end

local function describeResult(result)
    local lines = {}
    if not result.stopped then
        table.insert(lines, _("Sync finished."))
    elseif result.stopped.kind == "cancelled" then
        table.insert(lines, _("Sync cancelled."))
    else
        table.insert(lines, _("Sync stopped.") .. " " .. describeError(result.stopped))
    end
    table.insert(lines, "")
    table.insert(lines, T(_("Downloaded: %1"), result.downloaded))
    table.insert(lines, T(_("Removed: %1"), result.removed))
    table.insert(lines, T(_("Changes sent: %1"), result.sent))
    if result.remaining > 0 then
        table.insert(lines, T(_("Left for the next sync: %1"), result.remaining))
    end
    if #result.failures > 0 then
        table.insert(lines, "")
        table.insert(lines, T(_("Failed: %1"), #result.failures))
        for index = 1, math.min(#result.failures, MAX_LISTED_FAILURES) do
            local failure = result.failures[index]
            -- The rest of the sync went on, so it is this download that failed rather than the connection.
            local reason = failure.err.kind == "network" and _("The download failed.") or describeError(failure.err)
            table.insert(lines, "• " .. BD.auto(failure.title) .. ": " .. reason)
        end
        if #result.failures > MAX_LISTED_FAILURES then
            table.insert(lines, "…")
        end
    end
    return table.concat(lines, "\n")
end

function Cairn:init()
    self:onDispatcherRegisterActions()
    self.ui.menu:registerToMainMenu(self)
end

function Cairn:onDispatcherRegisterActions()
    Dispatcher:registerAction("cairn_sync", {
        category = "none", event = "CairnSync", title = _("Cairn: sync now"), general = true,
    })
    Dispatcher:registerAction("cairn_favourite", {
        category = "none", event = "CairnToggleFavourite", title = _("Cairn: favourite or unfavourite article"),
        reader = true,
    })
    Dispatcher:registerAction("cairn_archive", {
        category = "none", event = "CairnToggleArchive", title = _("Cairn: archive article"), reader = true,
    })
end

--- The open article: article, content_id, account. Nil when the open book isn't from Cairn.
function Cairn:openArticle()
    local path = Device.openFile(self.ui)
    if path then return store:find(path) end
end

function Cairn:addToMainMenu(menu_items)
    menu_items.cairn = {
        text = _("Cairn"),
        sorting_hint = "tools",
        sub_item_table = {
            {
                text = _("Sync now"),
                callback = function() self:onCairnSync() end,
                separator = true,
            },
            {
                text = _("Favourite this article"),
                enabled_func = function() return self:openArticle() ~= nil end,
                checked_func = function()
                    local article = self:openArticle()
                    return article ~= nil and article.is_favorite == true
                end,
                callback = function() self:onCairnToggleFavourite() end,
            },
            {
                text = _("Archive this article"),
                enabled_func = function() return self:openArticle() ~= nil end,
                checked_func = function()
                    local article, id, account = self:openArticle()
                    return article ~= nil and store:isArchiveQueued(account, id)
                end,
                callback = function() self:onCairnToggleArchive() end,
                separator = true,
            },
            {
                text_func = function()
                    local session = store:session()
                    return session and T(_("Sign out (%1)"), session.email) or _("Sign in")
                end,
                keep_menu_open = true,
                callback = function(menu)
                    if store:session() then self:signOut(menu) else self:showSignIn(menu) end
                end,
            },
            {
                -- The tokens belong to the server they came from, so changing it needs a new sign-in.
                text_func = function() return T(_("Server: %1"), BD.url(store:server())) end,
                enabled_func = function() return store:session() == nil end,
                help_text = _("Change this if you host Cairn yourself. Sign out first."),
                keep_menu_open = true,
                callback = function(menu) self:showServerDialog(menu) end,
            },
            {
                text_func = function()
                    local folder = filemanagerutil.abbreviate(store.data.folder or Device.defaultFolder())
                    return T(_("Download folder: %1"), BD.dirpath(folder))
                end,
                keep_menu_open = true,
                callback = function(menu)
                    require("ui/downloadmgr"):new{
                        onConfirm = function(path)
                            store:set("folder", path)
                            menu:updateItems()
                        end,
                    }:chooseDir()
                end,
            },
            {
                text_func = function() return T(_("Articles per sync: %1"), store:limit()) end,
                help_text = _("How many articles to download in one sync, newest first. The next sync continues."),
                keep_menu_open = true,
                callback = function(menu)
                    UIManager:show(SpinWidget:new{
                        title_text = _("Articles per sync"),
                        value = store:limit(),
                        value_min = 1,
                        value_max = 500,
                        value_hold_step = 10,
                        callback = function(spin)
                            store:set("limit", spin.value)
                            menu:updateItems()
                        end,
                    })
                end,
            },
        },
    }
end

function Cairn:showServerDialog(menu)
    local dialog
    dialog = InputDialog:new{
        title = _("Cairn server"),
        input = store:server(),
        buttons = {{
            { text = _("Cancel"), id = "close", callback = function() UIManager:close(dialog) end },
            {
                text = _("Save"),
                is_enter_default = true,
                callback = function()
                    local url = util.trim(dialog:getInputText()):gsub("/+$", "")
                    if not url:match("^https?://[^/]") then
                        showMessage(_("The server address has to start with https:// or http://."))
                        return
                    end
                    store:set("server", url)
                    UIManager:close(dialog)
                    menu:updateItems()
                end,
            },
        }},
    }
    UIManager:show(dialog)
    dialog:onShowKeyboard()
end

--- @param menu the open menu to refresh afterwards, if any
function Cairn:showSignIn(menu)
    local dialog
    dialog = MultiInputDialog:new{
        title = _("Sign in to Cairn"),
        fields = {
            { hint = _("Email") },
            { hint = _("Password"), text_type = "password" },
        },
        buttons = {{
            { text = _("Cancel"), id = "close", callback = function() UIManager:close(dialog) end },
            {
                text = _("Sign in"),
                callback = function()
                    local email, password = unpack(dialog:getFields())
                    email = util.trim(email)
                    if email == "" or password == "" then return end
                    NetworkMgr:runWhenConnected(function()
                        self:signIn(email, password, dialog, menu)
                    end)
                end,
            },
        }},
    }
    UIManager:show(dialog)
    dialog:onShowKeyboard()
end

function Cairn:signIn(email, password, dialog, menu)
    local info = InfoMessage:new{ text = _("Signing in…") }
    UIManager:show(info)
    UIManager:forceRePaint()
    local ok, err = api:signIn(email, password)
    UIManager:close(info)
    if ok then
        UIManager:close(dialog)
        if menu then menu:updateItems() end
        showMessage(_("Signed in. Use Sync now to download your articles."))
        warnIfUnsaved()
    elseif err.code == 401 or err.code == 400 then
        showMessage(_("The email or password is wrong."))
    elseif err.code == 429 then
        showMessage(_("Too many attempts to sign in. Wait a few minutes, then try again."))
    else
        showMessage(describeError(err))
    end
end

function Cairn:signOut(menu)
    local info = InfoMessage:new{ text = _("Signing out…") }
    UIManager:show(info)
    UIManager:forceRePaint()
    api:signOut()
    UIManager:close(info)
    menu:updateItems()
    showMessage(_("Signed out. Your downloaded articles are still here."))
    warnIfUnsaved()
end

function Cairn:onCairnSync()
    if not store:session() then
        self:showSignIn()
        return true
    end
    NetworkMgr:runWhenConnected(function()
        Trapper:wrap(function() self:sync() end)
    end)
    return true
end

function Cairn:sync()
    -- Checked here, as a second tap can come while Wi-Fi is still connecting.
    if syncing then return end
    syncing = true
    if self.ui.document then
        -- Brings the open article's reading position up to date.
        self.ui:handleEvent(Event:new("SaveSettings"))
    end
    Trapper:setPausedText(_("Cancel the sync?"), _("Cancel sync"), _("Continue"))
    local ok, result = xpcall(function()
        return Sync.run(store, api, Device.new(self.ui, store))
    end, debug.traceback)
    Trapper:reset()
    syncing = false
    if ok then
        showMessage(describeResult(result))
    else
        logger.err("Cairn: sync failed:", result)
        showMessage(_("The sync failed. The details are in KOReader's log."))
    end
    if self.ui.file_chooser then self.ui:onRefresh() end
end

function Cairn:onCairnToggleFavourite()
    local article, id, account = self:openArticle()
    if article then
        showNotification(store:toggleFavourite(account, id)
            and _("Added to favourites")
            or _("Removed from favourites"))
        warnIfUnsaved()
    end
    return true
end

function Cairn:onCairnToggleArchive()
    local article, id, account = self:openArticle()
    if article then
        showNotification(store:toggleArchive(account, id)
            and _("Will be archived at the next sync")
            or _("Won't be archived"))
        warnIfUnsaved()
    end
    return true
end

--- Notices a finished article right away: its file and reading status may be deleted before the next sync.
function Cairn:onCloseDocument()
    local article, id, account = self:openArticle()
    if article then
        self.ui:handleEvent(Event:new("SaveSettings"))
        store:noteFinished(account, id, Device.new(self.ui, store).isFinished(article.path))
    end
end

--- KOReader calls this regularly and before it exits: another chance to save what a full disk refused.
function Cairn:onFlushSettings()
    if store.unsaved then store:flush() end
end

return Cairn
