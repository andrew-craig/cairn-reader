-- A fake Cairn server behind LuaSocket's interface, and stand-ins for the KOReader modules the plugin's network, store
-- and sync code uses. Load it with dofile before requiring the plugin's modules.

local dkjson = require("dkjson")
local lfs = require("lfs")

local helper = {}

local current_server

package.loaded["luasettings"] = {
    open = function(_, path)
        local ok, data = pcall(dofile, path)
        return { data = ok and data or {} }
    end,
}
package.loaded["libs/libkoreader-lfs"] = lfs
package.loaded["dump"] = function(data) return require("pl.pretty").write(data) end
package.loaded["ffi/util"] = { fsyncOpenedFile = function() end, fsyncDirectory = function() end }

local function fileSink(handle)
    return function(chunk)
        if chunk then return handle:write(chunk) end
        handle:close()
        return 1
    end
end

package.loaded["json"] = {
    encode = dkjson.encode,
    decode = function(text)
        -- KOReader's JSON module decodes null to a function.
        local value, _, err = dkjson.decode(text, 1, function() end)
        if err then error(err) end
        return value
    end,
}
package.loaded["ltn12"] = {
    source = {
        string = function(text)
            return function()
                local chunk = text
                text = nil
                return chunk
            end
        end,
    },
}
package.loaded["socketutil"] = {
    FILE_BLOCK_TIMEOUT = 15,
    FILE_TOTAL_TIMEOUT = 60,
    SINK_TIMEOUT_CODE = "sink timeout",
    set_timeout = function() end,
    reset_timeout = function() end,
    file_sink = fileSink,
    table_sink = function(chunks)
        return function(chunk)
            if chunk then table.insert(chunks, chunk) end
            return 1
        end
    end,
}
package.loaded["socket.http"] = {
    request = function(request) return current_server:request(request) end,
}

helper.ALICE = "aaaaaaaa-0000-4000-8000-000000000001"
helper.BOB = "bbbbbbbb-0000-4000-8000-000000000002"

function helper.id(number)
    return string.format("%08x-0000-4000-8000-000000000000", number)
end

-- The server ---------------------------------------------------------------------------------------------------------

local Server = {}
Server.__index = Server

--- `server.fault = function(method, path)` may return:
-- "offline" (never arrives), "lost" (handled, but the reply is lost), "cut" (the connection drops halfway),
-- "short" (half the body, without an error) or { code, body }.
function helper.newServer()
    current_server = setmetatable({
        articles = {},
        requests = {},
        user_id = helper.ALICE,
        serial = 0,
        fault = function() end,
    }, Server)
    return current_server
end

function Server:add(number, fields)
    local article = {
        id = helper.id(number),
        title = "Article " .. number,
        content_hash = "hash-" .. number,
        status = "unread",
        is_favorite = false,
    }
    for key, value in pairs(fields or {}) do article[key] = value end
    table.insert(self.articles, article)
    return article
end

function Server:find(id)
    for _, article in ipairs(self.articles) do
        if article.id == id then return article end
    end
end

function Server:count(method, pattern)
    local count = 0
    for _, request in ipairs(self.requests) do
        if request.method == method and request.path:match(pattern) then count = count + 1 end
    end
    return count
end

function Server:expireAccessToken()
    self.access_token = "expired"
end

function Server:revokeSession()
    self.access_token = "revoked"
    self.refresh_token = "revoked"
end

function Server:issueTokens()
    self.serial = self.serial + 1
    self.access_token = "access-" .. self.serial
    self.refresh_token = "refresh-" .. self.serial
    return 200, { data = {
        user = { id = self.user_id },
        access_token = self.access_token,
        refresh_token = self.refresh_token,
    } }
end

function Server:handle(method, path, body, token)
    local failure = { error = "error", message = "error" }
    if path == "/api/v1/auth/login" then
        if body.password ~= "right" then return 401, failure end
        return self:issueTokens()
    elseif path == "/api/v1/auth/refresh" then
        if body.refresh_token ~= self.refresh_token then return 401, failure end
        return self:issueTokens()
    elseif path == "/api/v1/auth/logout" then
        self:revokeSession()
        return 200, { data = {} }
    end

    if token ~= "Bearer " .. self.access_token then return 401, failure end
    local user_id, rest = path:match("^/api/v1/content/user/([^/?]+)(.*)$")
    if user_id ~= self.user_id then return 403, failure end

    if rest:sub(1, 1) == "?" then
        local limit = tonumber(rest:match("limit=(%d+)"))
        local offset = tonumber(rest:match("cursor=c(%d+)") or 0)
        local matching, data = {}, {}
        for _, article in ipairs(self.articles) do
            if article.status ~= "archived" then table.insert(matching, article) end
        end
        for index = offset + 1, math.min(offset + limit, #matching) do
            local article = matching[index]
            table.insert(data, {
                content_id = article.id,
                status = article.status,
                is_favorite = article.is_favorite,
                content = { title = article.title, content_hash = article.content_hash },
            })
        end
        local has_more = offset + limit < #matching
        return 200, {
            data = setmetatable(data, { __jsontype = "array" }),
            pagination = { has_more = has_more, cursor = has_more and "c" .. offset + limit or "" },
        }
    end

    local article = self:find(rest:match("^/([%x%-]+)"))
    if not article then return 404, failure end
    if method == "PATCH" then
        for key, value in pairs(body) do article[key] = value end
        return 200, { data = { content_id = article.id } }
    end
    return 200, "PK epub of " .. article.title .. " " .. article.content_hash
end

function Server:request(request)
    local path = request.url:match("^https://cairnreader%.app(.*)$")
    local body = request.source and dkjson.decode(request.source())
    table.insert(self.requests, { method = request.method, path = path, body = body })

    local fault = self.fault(request.method, path)
    if fault == "offline" then return nil, "connection refused" end
    local code, reply
    if type(fault) == "table" then
        code, reply = fault[1], fault[2]
    else
        code, reply = self:handle(request.method, path, body, request.headers["Authorization"])
    end
    if fault == "lost" then return nil, "timeout" end

    local text = type(reply) == "string" and reply or dkjson.encode(reply)
    local headers = { ["content-length"] = tostring(#text) }
    if fault == "cut" or fault == "short" then text = text:sub(1, #text / 2) end
    request.sink(text)
    request.sink(nil)
    if fault == "cut" then return nil, "closed" end
    return 1, code, headers
end

-- The device ---------------------------------------------------------------------------------------------------------

--- The settings file. While `broken`, saving fails.
function helper.newSettings()
    local settings = { path = os.tmpname() }
    function settings.read() return dofile(settings.path) end
    function settings.setBroken(broken)
        if broken then
            -- A folder in the way of the new file, as filling the disk isn't practical.
            assert(lfs.mkdir(settings.path .. ".new"))
            assert(io.open(settings.path .. ".new/x", "w")):close()
        else
            os.remove(settings.path .. ".new/x")
            os.remove(settings.path .. ".new")
        end
    end
    function settings.cleanUp()
        settings.setBroken(false)
        os.remove(settings.path)
    end
    return settings
end

--- A device with a real download folder. Set `open`, `finished[path]` or `cancel_at` (a step name) to steer it.
function helper.newDevice()
    local folder = os.tmpname()
    os.remove(folder)
    assert(lfs.mkdir(folder))
    local device = { path = folder, finished = {}, steps = {} }
    function device.folder() return folder end
    function device.exists(path) return lfs.attributes(path, "mode") == "file" end
    function device.isOpen(path) return device.open == path end
    function device.isFinished(path) return device.finished[path] == true end
    function device.remove(path) return os.remove(path) end
    function device.progress(step)
        table.insert(device.steps, step)
        if device.on_progress then device.on_progress(step) end
        return step ~= device.cancel_at
    end

    --- Every file name in the folder, hidden ones included, in order.
    function device.files()
        local names = {}
        for name in lfs.dir(folder) do
            if name ~= "." and name ~= ".." then table.insert(names, name) end
        end
        table.sort(names)
        return names
    end
    function device.write(name, text)
        local file = assert(io.open(folder .. "/" .. name, "wb"))
        file:write(text)
        file:close()
    end
    function device.read(path)
        local file = assert(io.open(path, "rb"))
        local text = file:read("*a")
        file:close()
        return text
    end
    function device.cleanUp()
        for _, name in ipairs(device.files()) do os.remove(folder .. "/" .. name) end
        lfs.rmdir(folder)
    end
    return device
end

return helper
