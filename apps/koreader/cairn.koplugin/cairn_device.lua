--[[--
What a sync needs from KOReader and the file system.
]]

local Input = require("device").input
local DocSettings = require("docsettings")
local ReadHistory = require("readhistory")
local Trapper = require("ui/trapper")
local ffiUtil = require("ffi/util")
local filemanagerutil = require("apps/filemanager/filemanagerutil")
local lfs = require("libs/libkoreader-lfs")
local util = require("util")
local _ = require("gettext")
local T = ffiUtil.template

local Device = {}

--- The file of the open article or book, as the index spells it, or nil.
function Device.openFile(ui)
    return ui.document and ffiUtil.realpath(ui.document.file)
end

--- The folder new articles go to, before the user has picked one.
function Device.defaultFolder()
    local home = G_reader_settings:readSetting("home_dir") or filemanagerutil.getDefaultDir()
    return ffiUtil.joinPath(home, "Cairn")
end

--- @param ui the ReaderUI or FileManager the plugin runs in
function Device.new(ui, store)
    local device = {}

    function device.folder()
        local folder = store.data.folder or Device.defaultFolder()
        util.makePath(folder)
        return lfs.attributes(folder, "mode") == "directory" and ffiUtil.realpath(folder) or nil
    end

    function device.exists(path)
        return lfs.attributes(path, "mode") == "file"
    end

    function device.isOpen(path)
        return Device.openFile(ui) == path
    end

    function device.isFinished(path)
        local settings
        if device.isOpen(path) then
            -- KOReader before 2026 only saves the percentage when the book closes.
            if (ui.rolling or ui.paging):getLastPercent() == 1 then return true end
            settings = ui.doc_settings
        elseif DocSettings:hasSidecarFile(path) then
            settings = DocSettings:open(path)
        else
            return false
        end
        local summary = settings:readSetting("summary")
        return summary ~= nil and summary.status == "complete" or settings:readSetting("percent_finished") == 1
    end

    --- Deletes the file with its KOReader settings, history entry and place in collections.
    function device.remove(path)
        if not require("apps/filemanager/filemanager"):deleteFile(path, true) then return false end
        -- By default KOReader only greys out the history entries of deleted files.
        ReadHistory:removeItemByPath(path)
        return true
    end

    --- Shows how far the sync is. Returns false when the user cancelled it.
    function device.progress(step, index, total, title)
        local text
        if step == "send" then
            text = T(_("Sending changes to Cairn: %1 of %2"), index, total)
        elseif step == "list" then
            text = _("Checking your articles…")
        else
            text = T(_("Downloading %1 of %2:\n%3"), index, total, title)
        end
        local go_on = Trapper:info(text .. "\n\n" .. _("Tap to cancel."))
        -- KOReader ignores taps for up to 0.8 s after each new message. When requests are quick, that is all the time.
        Input:inhibitInputUntil(false)
        return go_on
    end

    return device
end

return Device
