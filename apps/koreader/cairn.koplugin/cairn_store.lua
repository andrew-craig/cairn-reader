--[[--
Everything the plugin keeps between runs: settings, the signed-in session, and for each account an index of the
articles it downloaded and a queue of changes Cairn doesn't have yet.

Accounts are kept apart by user ID. Signing in as someone else starts from an empty index and queue, so one person's
changes are never sent, and their files never removed, on behalf of another.

    accounts[user_id].articles[content_id] = { path, title, content_hash, is_favorite, requested_status }
    accounts[user_id].queue[content_id] = { status, is_favorite }

Every change is saved straight away: e-readers lose power without warning. When that fails, `unsaved` is true and the
change is kept in memory; the next save includes it.
]]

local LuaSettings = require("luasettings")
local dump = require("dump")
local ffiUtil = require("ffi/util")
local lfs = require("libs/libkoreader-lfs")

local DEFAULT_SERVER = "https://cairnreader.app"
local DEFAULT_LIMIT = 30

local Store = {}
Store.__index = Store

function Store:new(path)
    return setmetatable({ path = path, data = LuaSettings:open(path).data, unsaved = false }, self)
end

--- Saves to a new file first, so a full disk or a power cut leaves the previous one intact. LuaSettings:flush doesn't
-- do that, and doesn't report errors. The size is what shows a failed write: once LuaJIT has compiled file:write and
-- file:flush, they repeat a failed call and return the second result.
-- @return whether everything is saved
function Store:flush()
    local new_path = self.path .. ".new"
    local text = "return " .. dump(self.data, nil, true) .. "\n"
    local file = io.open(new_path, "wb")
    if file then
        file:write(text)
        ffiUtil.fsyncOpenedFile(file)
        file:close()
    end
    local ok = file and lfs.attributes(new_path, "size") == #text and os.rename(new_path, self.path)
    if ok then
        ffiUtil.fsyncDirectory(self.path)
    else
        os.remove(new_path)
    end
    self.unsaved = not ok
    return not self.unsaved
end

function Store:set(key, value)
    self.data[key] = value
    return self:flush()
end

function Store:server()
    return self.data.server or DEFAULT_SERVER
end

function Store:limit()
    return self.data.limit or DEFAULT_LIMIT
end

--- The signed-in session: { user_id, email, access_token, refresh_token }, or nil.
function Store:session()
    return self.data.session
end

function Store:setTokens(access_token, refresh_token)
    self.data.session.access_token = access_token
    self.data.session.refresh_token = refresh_token
    return self:flush()
end

function Store:account(user_id)
    local accounts = self.data.accounts or {}
    self.data.accounts = accounts
    accounts[user_id] = accounts[user_id] or { articles = {}, queue = {} }
    return accounts[user_id]
end

--- Finds a downloaded article by its file, whichever account it belongs to.
-- @return article, content_id, account
function Store:find(path)
    for _, account in pairs(self.data.accounts or {}) do
        for id, article in pairs(account.articles) do
            if article.path == path then return article, id, account end
        end
    end
end

--- Queues a change. A newer value for the same article and field replaces the older one.
function Store:enqueue(account, id, field, value)
    account.queue[id] = account.queue[id] or {}
    account.queue[id][field] = value
    self:flush()
end

--- Drops changes from the queue, except fields that got a different value in the meantime.
function Store:dequeue(account, id, changes)
    local entry = account.queue[id]
    if not entry then return end
    for field, value in pairs(changes) do
        if entry[field] == value then entry[field] = nil end
    end
    if next(entry) == nil then account.queue[id] = nil end
    self:flush()
end

--- Queues "completed" when an article is newly finished.
-- `requested_status` remembers what this copy already asked for, so it is asked only once: a later sync doesn't undo
-- what the user has since done in another app, and finishing an article doesn't bring it back from the archive.
function Store:noteFinished(account, id, finished)
    local article = account.articles[id]
    if finished and not article.requested_status then
        article.requested_status = "completed"
        self:enqueue(account, id, "status", "completed")
    elseif not finished and article.requested_status == "completed" then
        article.requested_status = nil
        self:dequeue(account, id, { status = "completed" })
        self:flush()
    end
end

function Store:toggleFavourite(account, id)
    local article = account.articles[id]
    article.is_favorite = not article.is_favorite
    self:enqueue(account, id, "is_favorite", article.is_favorite)
    return article.is_favorite
end

function Store:isArchiveQueued(account, id)
    local entry = account.queue[id]
    return entry ~= nil and entry.status == "archived"
end

--- Queues the article for the archive, or takes it off the queue again.
function Store:toggleArchive(account, id)
    local archive = not self:isArchiveQueued(account, id)
    account.articles[id].requested_status = archive and "archived" or nil
    if archive then
        self:enqueue(account, id, "status", "archived")
    else
        self:dequeue(account, id, { status = "archived" })
    end
    return archive
end

return Store
