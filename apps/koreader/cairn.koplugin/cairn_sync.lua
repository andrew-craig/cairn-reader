--[[--
One sync: send the queued changes, list all of Reads, remove what is no longer there to read, download what is new.

Everything KOReader-specific is behind `device` (see cairn_device.lua), so this runs in plain LuaJIT tests.

What is on the device follows from the complete list alone: an article is removed once it is completed, archived or gone
from Reads. Changes are sent before listing, so an article finished or archived here is removed because Cairn's own list
confirms it. Without a complete list nothing is removed.
]]

local Sync = {}

local TEMP_NAME = ".cairn-download.part"
local MAX_TITLE_BYTES = 120

--- A file name that is safe on FAT32 and can't point outside its folder.
function Sync.fileName(title, id)
    title = title:gsub('[%c%s\\/:*?"<>|]+', " "):gsub("^[%s.]+", "")
    -- Don't cut a UTF-8 character in half: continuation bytes are 128 to 191.
    local length = MAX_TITLE_BYTES
    while length > 0 and (title:byte(length + 1) or 0) >= 128 and title:byte(length + 1) < 192 do
        length = length - 1
    end
    title = title:sub(1, length):gsub("%s+$", "")
    if title == "" then title = "Untitled" end
    return title .. " [" .. id .. "]"
end

--- A path in the folder that isn't taken. The user's own files, or another account's copy, are never overwritten.
local function freePath(folder, item, device)
    local base = folder .. "/" .. Sync.fileName(item.title, item.id)
    local path = base .. ".epub"
    local number = 2
    while device.exists(path) do
        path = base .. " (" .. number .. ").epub"
        number = number + 1
    end
    return path
end

local function isReadable(item)
    return item ~= nil and (item.status == "unread" or item.status == "reading")
end

--- A status this version doesn't know doesn't count: removing an article deletes the user's highlights too.
local function isDone(item)
    return item == nil or item.status == "completed" or item.status == "archived"
end

--- Called before each request. Going on when nothing can be saved would lose track of what is done.
-- @return the error that stops the sync, or nil
local function nextStep(store, device, ...)
    if store.unsaved then return { kind = "file" } end
    if not device.progress(...) then return { kind = "cancelled" } end
end

local function addFailure(result, title, err)
    table.insert(result.failures, { title = title, err = err })
end

local function noteFinished(store, account, device)
    for id, article in pairs(account.articles) do
        if device.exists(article.path) then
            store:noteFinished(account, id, device.isFinished(article.path))
        end
    end
end

--- @return the error that stops the sync, or nil
local function sendQueue(store, account, api, device, result)
    local ids = {}
    for id in pairs(account.queue) do table.insert(ids, id) end
    for index, id in ipairs(ids) do
        local stopped = nextStep(store, device, "send", index, #ids)
        if stopped then return stopped end
        local entry = account.queue[id]
        if entry then
            local changes = { status = entry.status, is_favorite = entry.is_favorite }
            local ok, err = api:update(id, changes)
            if ok then
                store:dequeue(account, id, changes)
                result.sent = result.sent + 1
            elseif err.kind == "session" or err.kind == "network" or err.kind == "file" then
                return err
            else
                if err.kind == "rejected" then store:dequeue(account, id, changes) end
                -- A 404 means the article is no longer in the user's Cairn, so there is nothing left to change.
                if err.code ~= 404 then
                    addFailure(result, account.articles[id] and account.articles[id].title or id, err)
                end
            end
        end
    end
end

local function applyListing(store, account, items, device, result)
    local listed = {}
    for _, item in ipairs(items) do listed[item.id] = item end

    for id, article in pairs(account.articles) do
        local item, queued = listed[id], account.queue[id]
        if not isDone(item) then
            if not queued or queued.is_favorite == nil then article.is_favorite = item.is_favorite end
        elseif not device.isOpen(article.path) then
            if not device.exists(article.path) then
                account.articles[id] = nil
            elseif device.remove(article.path) then
                account.articles[id] = nil
                result.removed = result.removed + 1
            else
                addFailure(result, article.title, { kind = "file" })
            end
        end
    end
    store:flush()
end

--- Downloads one article, or a newer version of one that is on the device.
local function fetch(store, account, item, folder, api, device)
    local temp = folder .. "/" .. TEMP_NAME
    local ok, err = api:download(item.id, temp)
    if not ok then
        os.remove(temp)
        return nil, err
    end

    local article = account.articles[item.id]
    -- A newer version keeps the file name, and with it KOReader's settings and reading position.
    if not article or not device.exists(article.path) then
        article = { path = freePath(folder, item, device), title = item.title, is_favorite = item.is_favorite }
        -- Known before the file is there: a crash in between must not leave a file nobody removes.
        account.articles[item.id] = article
        if not store:flush() then
            os.remove(temp)
            return nil, { kind = "file" }
        end
    end
    if not os.rename(temp, article.path) then
        os.remove(temp)
        return nil, { kind = "file" }
    end
    article.title = item.title
    article.content_hash = item.content_hash
    store:flush()
    return true
end

--- @return the error that stops the sync, or nil
local function downloadNew(store, account, items, api, device, result)
    local wanted = {}
    for _, item in ipairs(items) do
        local article, queued = account.articles[item.id], account.queue[item.id]
        local on_device = article and device.exists(article.path)
        local current = on_device and (article.content_hash == item.content_hash or device.isOpen(article.path))
        if isReadable(item) and not current and not (queued and queued.status) then table.insert(wanted, item) end
    end
    result.remaining = #wanted
    if #wanted == 0 then return end

    local folder = device.folder()
    if not folder then return { kind = "file" } end
    os.remove(folder .. "/" .. TEMP_NAME)

    local limit = store:limit()
    for index, item in ipairs(wanted) do
        if result.downloaded == limit then return end
        local total = math.min(#wanted, limit + index - 1 - result.downloaded)
        local stopped = nextStep(store, device, "download", index, total, item.title)
        if stopped then return stopped end
        local ok, err = fetch(store, account, item, folder, api, device)
        if ok then
            result.downloaded = result.downloaded + 1
        elseif err.kind == "session" or err.kind == "file" or (err.kind == "network" and not api:isReachable()) then
            return err
        elseif err.code ~= 404 or err.kind == "network" then
            addFailure(result, item.title, err)
        end
        result.remaining = #wanted - index
    end
end

--- Runs a sync for the signed-in user.
-- @return { sent, removed, downloaded, remaining, failures = { { title, err } }, stopped = err or nil }, where
-- `remaining` is what the limit or an early stop left for the next sync
function Sync.run(store, api, device)
    local result = { sent = 0, removed = 0, downloaded = 0, remaining = 0, failures = {} }
    local account = store:account(store:session().user_id)

    if store.unsaved then store:flush() end
    noteFinished(store, account, device)
    result.stopped = sendQueue(store, account, api, device, result)
    if result.stopped then return result end

    local items, err = api:listReads(function() return nextStep(store, device, "list") end)
    if not items then
        result.stopped = err
        return result
    end
    applyListing(store, account, items, device, result)
    result.stopped = downloadNew(store, account, items, api, device, result)
    if store.unsaved and not result.stopped then result.stopped = { kind = "file" } end
    return result
end

return Sync
