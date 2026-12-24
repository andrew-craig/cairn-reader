--[[--
Cairn's REST API over KOReader's LuaSocket.

Failed calls return nil and an error { kind, code }:

- "session": the user has to sign in again
- "network": no usable reply. Includes replies that aren't JSON, which come from something in between (a Wi-Fi login
  page, a proxy whose server is down) and say nothing about the account or the article
- "server": Cairn replied, but can't handle the request now
- "rejected": Cairn replied that the request is wrong, so repeating it is pointless
- "file": the download or the plugin's own data can't be saved
- "cancelled": the user stopped the sync

KOReader doesn't check HTTPS certificates (LuaSec's default), and neither does this. Never log tokens or passwords.
]]

local JSON = require("json")
local http = require("socket.http")
local lfs = require("libs/libkoreader-lfs")
local ltn12 = require("ltn12")
local socketutil = require("socketutil")

local PAGE_SIZE = 100
local REFRESH_ATTEMPTS = 3
-- The server builds the EPUB, images included, before it sends the first byte.
local EPUB_BLOCK_TIMEOUT = 60
local EPUB_TOTAL_TIMEOUT = 300

local Api = {}
Api.__index = Api

function Api:new(store)
    return setmetatable({ store = store }, self)
end

--- IDs end up in URLs and file names, so nothing but a UUID will do.
local function isId(value)
    return type(value) == "string" and #value == 36 and value:match("^[%x%-]+$") ~= nil
end

local function decode(text)
    local ok, value = pcall(JSON.decode, text)
    return ok and type(value) == "table" and value or nil
end

local function errorFor(reply)
    if not reply or not reply.json then
        return { kind = "network", code = reply and reply.code }
    end
    local code = reply.code
    local rejected = code >= 400 and code < 500 and code ~= 401 and code ~= 408 and code ~= 429
    return { kind = rejected and "rejected" or "server", code = code }
end

--- Sends one request.
-- @param save_to file to save the reply to, instead of reading it as JSON
-- @return { code, headers, json }, or nil and an error when there was no reply
function Api:send(method, path, body, token, save_to)
    local request = {
        method = method,
        url = self.store:server() .. path,
        headers = { ["Accept"] = "application/json, application/epub+zip" },
        -- A redirect would take the token along to wherever it points.
        redirect = false,
    }
    if token then request.headers["Authorization"] = "Bearer " .. token end
    if body then
        local text = JSON.encode(body)
        request.source = ltn12.source.string(text)
        request.headers["Content-Type"] = "application/json"
        request.headers["Content-Length"] = tostring(#text)
    end

    local chunks = {}
    local file
    local received = 0
    if save_to then
        file = io.open(save_to, "wb")
        if not file then return nil, { kind = "file" } end
        socketutil:set_timeout(EPUB_BLOCK_TIMEOUT, EPUB_TOTAL_TIMEOUT)
        local file_sink = socketutil.file_sink(file)
        request.sink = function(chunk, source_err)
            local ok, err = file_sink(chunk, source_err)
            if chunk and err ~= socketutil.SINK_TIMEOUT_CODE then received = received + #chunk end
            return ok, err
        end
    else
        socketutil:set_timeout(socketutil.FILE_BLOCK_TIMEOUT, socketutil.FILE_TOTAL_TIMEOUT)
        request.sink = socketutil.table_sink(chunks)
    end
    local _, code, headers = http.request(request)
    socketutil:reset_timeout()

    if file then
        if io.type(file) == "file" then file:close() end
        -- The sink ignores errors when it closes the file, and file:flush can hide them (see Store:flush).
        if lfs.attributes(save_to, "size") ~= received then return nil, { kind = "file" } end
    end
    if not headers then return nil, { kind = "network" } end
    return { code = code, headers = headers, json = decode(table.concat(chunks)) }
end

--- Exchanges the refresh token for new tokens. The server takes each refresh token only once, so the new one is saved
-- before anything else happens.
function Api:refresh()
    local reply
    for _ = 1, REFRESH_ATTEMPTS do
        reply = self:send("POST", "/api/v1/auth/refresh", { refresh_token = self.store:session().refresh_token })
        if reply and reply.json then break end
    end
    local data = reply and reply.json and reply.json.data
    if reply and reply.code == 200 and type(data) == "table"
        and type(data.access_token) == "string" and type(data.refresh_token) == "string" then
        -- If saving fails, the store still has the new tokens in memory and saves them later.
        if not self.store:setTokens(data.access_token, data.refresh_token) then return nil, { kind = "file" } end
        return true
    end
    if reply and reply.json and reply.code == 401 then
        self.store:set("session", nil)
        return nil, { kind = "session" }
    end
    -- Without an access token no other request can succeed either.
    return nil, { kind = "network", code = reply and reply.code }
end

--- Sends a request as the signed-in user, refreshing the access token when the server says it has expired.
function Api:sendSignedIn(method, path, body, save_to)
    if not self.store:session() then return nil, { kind = "session" } end
    local function attempt()
        return self:send(method, path, body, self.store:session().access_token, save_to)
    end

    local reply, err = attempt()
    if reply and reply.code == 401 then
        local ok, refresh_err = self:refresh()
        if not ok then return nil, refresh_err end
        reply, err = attempt()
    end
    return reply, err
end

function Api:userPath(suffix)
    return "/api/v1/content/user/" .. self.store:session().user_id .. (suffix or "")
end

function Api:signIn(email, password)
    local reply = self:send("POST", "/api/v1/auth/login", { email = email, password = password })
    local data = reply and reply.code == 200 and reply.json and reply.json.data
    if not data then return nil, errorFor(reply) end
    if type(data) ~= "table" or type(data.user) ~= "table" or not isId(data.user.id)
        or type(data.access_token) ~= "string" or type(data.refresh_token) ~= "string" then
        return nil, { kind = "server", code = reply.code }
    end
    self.store:set("session", {
        user_id = data.user.id,
        email = email,
        access_token = data.access_token,
        refresh_token = data.refresh_token,
    })
    return true
end

--- Signs out here even if the server can't be reached.
function Api:signOut()
    self:send("POST", "/api/v1/auth/logout", { refresh_token = self.store:session().refresh_token })
    self.store:set("session", nil)
end

--- Lists all of Reads, newest first. Archived articles are never in it.
-- @param on_page called before each page; returns an error to stop with, or nil
-- @return an array of { id, title, content_hash, status, is_favorite }, only if every page arrived
function Api:listReads(on_page)
    local items = {}
    local cursor
    repeat
        local stopped = on_page()
        if stopped then return nil, stopped end
        local path = self:userPath("?list=reads&limit=" .. PAGE_SIZE)
        if cursor then
            path = path .. "&cursor=" .. cursor:gsub("[^%w%-_]", function(char)
                return string.format("%%%02X", char:byte())
            end)
        end
        local reply, err = self:sendSignedIn("GET", path)
        if not reply then return nil, err end
        if reply.code ~= 200 or not reply.json then return nil, errorFor(reply) end

        local malformed = { kind = "server", code = reply.code }
        local data, pagination = reply.json.data, reply.json.pagination
        if type(data) ~= "table" or type(pagination) ~= "table" or type(pagination.has_more) ~= "boolean" then
            return nil, malformed
        end
        for _, item in ipairs(data) do
            local content = type(item) == "table" and item.content
            if type(content) ~= "table" or not isId(item.content_id) then return nil, malformed end
            table.insert(items, {
                id = item.content_id,
                title = type(content.title) == "string" and content.title or "",
                content_hash = type(content.content_hash) == "string" and content.content_hash or nil,
                status = item.status,
                is_favorite = item.is_favorite == true,
            })
        end

        local previous = cursor
        cursor = nil
        if pagination.has_more then
            cursor = pagination.cursor
            if type(cursor) ~= "string" or cursor == "" or cursor == previous then return nil, malformed end
        end
    until not cursor
    return items
end

--- Changes an article's status or favourite flag.
function Api:update(id, changes)
    local reply, err = self:sendSignedIn("PATCH", self:userPath("/" .. id), changes)
    if not reply then return nil, err end
    if reply.code ~= 200 or not reply.json then return nil, errorFor(reply) end
    return true
end

--- Downloads an article to a file. The file is only usable if this returns true.
function Api:download(id, path)
    local reply, err = self:sendSignedIn("GET", self:userPath("/" .. id .. "/epub"), nil, path)
    if not reply then return nil, err end

    local file = io.open(path, "rb")
    if not file then return nil, { kind = "file" } end
    if reply.code ~= 200 then
        reply.json = decode(file:read("*a"))
        file:close()
        return nil, errorFor(reply)
    end
    local is_zip = file:read(2) == "PK"
    local size = file:seek("end")
    file:close()
    -- LuaSocket itself fails a chunked reply that ends early.
    local expected = tonumber(reply.headers["content-length"])
    if not is_zip or not (size == expected or (not expected and reply.headers["transfer-encoding"])) then
        return nil, { kind = "network", code = reply.code }
    end
    return true
end

--- Whether Cairn still answers, to tell a lost connection from an article that keeps failing.
function Api:isReachable()
    local reply = self:sendSignedIn("GET", self:userPath("?list=reads&limit=1"))
    return reply ~= nil and reply.code == 200 and reply.json ~= nil
end

return Api
