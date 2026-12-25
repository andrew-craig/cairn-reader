local lfs = require("lfs")
local helper = dofile("spec/helper.lua")
local Api = require("cairn_api")
local Store = require("cairn_store")
local Sync = require("cairn_sync")

local id = helper.id

describe("sync", function()
    local server, settings, store, api, device

    local function sync() return Sync.run(store, api, device) end

    local function restart()
        store = Store:new(settings.path)
        api = Api:new(store)
    end

    local function account() return store:account(store:session().user_id) end
    local function article(number) return account().articles[id(number)] end
    local function fileName(number) return "Article " .. number .. " [" .. id(number) .. "].epub" end

    local function failFor(number, fault)
        return function(_, path)
            if path:find(id(number), 1, true) then return fault end
        end
    end

    before_each(function()
        server = helper.newServer()
        settings = helper.newSettings()
        store = Store:new(settings.path)
        api = Api:new(store)
        device = helper.newDevice()
        assert(api:signIn("alice@example.com", "right"))
    end)

    after_each(function()
        device.cleanUp()
        settings.cleanUp()
    end)

    describe("downloading", function()
        it("downloads unread and reading articles only", function()
            server:add(1)
            server:add(2, { status = "reading" })
            server:add(3, { status = "completed" })
            server:add(4, { status = "archived" })
            local result = sync()
            assert.are.same({ fileName(1), fileName(2) }, device.files())
            assert.are.equal(2, result.downloaded)
            assert.is_nil(result.stopped)
        end)

        it("follows the list over every page", function()
            for number = 1, 250 do server:add(number) end
            store:set("limit", 500)
            assert.are.equal(250, sync().downloaded)
            assert.are.equal(3, server:count("GET", "list=reads"))
        end)

        it("stops at the limit, newest first, and continues at the next sync", function()
            for number = 1, 5 do server:add(number) end
            store:set("limit", 3)
            local result = sync()
            assert.are.same({ fileName(1), fileName(2), fileName(3) }, device.files())
            assert.are.equal(2, result.remaining)
            result = sync()
            assert.are.equal(2, result.downloaded)
            assert.are.equal(0, result.remaining)
            assert.are.equal(0, result.removed)
        end)

        it("skips articles it has, unless their content changed", function()
            server:add(1)
            local changed = server:add(2)
            sync()
            assert.are.equal(0, sync().downloaded)

            changed.content_hash = "new"
            changed.title = "A new title"
            assert.are.equal(1, sync().downloaded)
            assert.are.same({ fileName(1), fileName(2) }, device.files())
            assert.are.equal("PK epub of A new title new", device.read(article(2).path))
            assert.are.equal(0, sync().downloaded)
        end)

        it("downloads an article again when its file was deleted by hand", function()
            server:add(1)
            sync()
            os.remove(article(1).path)
            assert.are.equal(1, sync().downloaded)
            assert.are.same({ fileName(1) }, device.files())
        end)

        it("leaves nothing behind when a download is cut off or incomplete", function()
            server:add(1)
            for _, fault in ipairs({ "cut", "short", "offline" }) do
                server.fault = failFor(1, fault)
                local result = sync()
                assert.are.equal(1, #result.failures)
                assert.are.equal(0, result.downloaded)
                assert.are.same({}, device.files())
            end
            server.fault = function() end
            assert.are.equal(1, sync().downloaded)
        end)

        it("doesn't mistake a Wi-Fi login page for an article", function()
            server:add(1)
            server.fault = failFor(1, { 200, "<html>Welcome to the café</html>" })
            assert.are.equal(1, #sync().failures)
            assert.are.same({}, device.files())
        end)

        it("clears away a partial file from an earlier run", function()
            server:add(1)
            device.write(".cairn-download.part", "PK half")
            sync()
            assert.are.same({ fileName(1) }, device.files())
        end)

        it("keeps the old version when a newer one fails to download", function()
            local changed = server:add(1)
            sync()
            changed.content_hash = "new"
            server.fault = failFor(1, "cut")
            sync()
            assert.are.equal("PK epub of Article 1 hash-1", device.read(article(1).path))
            server.fault = function() end
            assert.are.equal(1, sync().downloaded)
        end)

        it("carries on after one failing article", function()
            for number = 1, 4 do server:add(number) end
            server.fault = failFor(2, { 500, { error = "internal" } })
            local result = sync()
            assert.are.equal(3, result.downloaded)
            assert.are.same({ { title = "Article 2", err = { kind = "server", code = 500 } } }, result.failures)
            assert.is_nil(result.stopped)
        end)

        it("stops at once when the connection is lost", function()
            for number = 1, 9 do server:add(number) end
            server.fault = function(_, path)
                if path:find("/epub", 1, true) and server:count("GET", "/epub") > 2 then server.offline = true end
                return server.offline and "offline" or nil
            end
            local result = sync()
            assert.are.equal("network", result.stopped.kind)
            assert.are.equal(2, result.downloaded)
            assert.are.equal(7, result.remaining)
            assert.are.equal(3, server:count("GET", "/epub"))
        end)

        it("passes over an article that is gone by the time it is downloaded", function()
            server:add(1)
            server:add(2)
            server.fault = failFor(1, { 404, { error = "not_found" } })
            local result = sync()
            assert.are.equal(1, result.downloaded)
            assert.are.same({}, result.failures)
        end)

        it("never overwrites a file it didn't download", function()
            server:add(1)
            device.write(fileName(1), "mine")
            sync()
            assert.are.equal("mine", device.read(device.path .. "/" .. fileName(1)))
            assert.are.equal(device.path .. "/" .. fileName(1):gsub("%.epub$", " (2).epub"), article(1).path)
        end)
    end)

    describe("file names", function()
        it("stay inside the folder and are safe on FAT32", function()
            assert.are.equal("etc passwd [x]", Sync.fileName("../../etc/passwd", "x"))
            assert.are.equal("What a b c [x]", Sync.fileName("What? a:b\n\"c\" ", "x"))
            assert.are.equal("Untitled [x]", Sync.fileName("...", "x"))
        end)

        it("don't cut UTF-8 characters in half", function()
            assert.are.equal(("é"):rep(60) .. " [x]", Sync.fileName(("é"):rep(100), "x"))
            assert.are.equal("a" .. ("é"):rep(59) .. " [x]", Sync.fileName("a" .. ("é"):rep(100), "x"))
            assert.are.equal(("日"):rep(40) .. " [x]", Sync.fileName(("日"):rep(41), "x"))
        end)

        it("can't be steered by a malformed ID", function()
            server:add(1).id = "../../../../../../../../../etc/passwd"
            assert.are.equal("server", sync().stopped.kind)
            assert.are.same({}, device.files())
        end)
    end)

    describe("removing", function()
        it("removes articles completed, archived or deleted elsewhere, and nothing else", function()
            for number = 1, 4 do server:add(number) end
            sync()
            device.write("My own book.epub", "mine")
            server.articles[1].status = "completed"
            server.articles[2].status = "archived"
            table.remove(server.articles, 3)
            local result = sync()
            assert.are.equal(3, result.removed)
            assert.are.same({ fileName(4), "My own book.epub" }, device.files())
        end)

        it("keeps an article with a status it doesn't know", function()
            server:add(1)
            sync()
            server.articles[1].status = "snoozed"
            local result = sync()
            assert.are.equal(0, result.removed)
            assert.are.same({ fileName(1) }, device.files())
        end)

        it("removes nothing when the list is incomplete", function()
            for number = 1, 150 do server:add(number) end
            store:set("limit", 500)
            sync()
            local before = device.files()
            local faults = {
                "offline",
                "cut",
                { 500, { error = "internal" } },
                { 200, "<html>Log in to the Wi-Fi</html>" },
                { 200, { data = {} } },
                { 200, '{ "data": null, "pagination": null }' },
                { 200, '{ "data": [null], "pagination": { "has_more": false } }' },
                { 200, '{ "data": [], "pagination": { "has_more": null } }' },
                { 200, { data = {}, pagination = { has_more = true, cursor = "" } } },
                { 200, { data = { { content_id = 5 } }, pagination = { has_more = false } } },
            }
            for _, fault in ipairs(faults) do
                server.fault = function(_, path) return path:find("cursor=", 1, true) and fault or nil end
                local result = sync()
                assert.is_not_nil(result.stopped)
                assert.are.equal(0, result.removed)
                assert.are.same(before, device.files())
            end
        end)

        it("never removes or replaces the open article", function()
            local finished, changed = server:add(1), server:add(2)
            sync()
            finished.status = "completed"
            changed.content_hash = "new"

            device.open = article(1).path
            sync()
            assert.is_true(device.exists(device.open))
            changed.content_hash = "newer"
            device.open = article(2).path
            local result = sync()
            assert.are.equal(1, result.removed)
            assert.are.equal(0, result.downloaded)
            assert.are.equal("PK epub of Article 2 new", device.read(device.open))

            device.open = nil
            assert.are.equal(1, sync().downloaded)
        end)

        it("keeps track of a file it couldn't delete", function()
            server:add(1)
            sync()
            server.articles[1].status = "completed"
            device.remove = function() return false end
            assert.are.equal(1, #sync().failures)
            assert.is_not_nil(article(1))
        end)
    end)

    describe("finished articles", function()
        it("are marked completed in Cairn, then removed", function()
            server:add(1)
            sync()
            device.finished[article(1).path] = true
            local result = sync()
            assert.are.equal("completed", server.articles[1].status)
            assert.are.equal(1, result.sent)
            assert.are.equal(1, result.removed)
            assert.are.same({}, device.files())
        end)

        it("keep their file and queue entry while Cairn can't take the change", function()
            server:add(1)
            sync()
            device.finished[article(1).path] = true
            for _, fault in ipairs({ "offline", { 503, { error = "unavailable" } }, { 200, "<html></html>" } }) do
                server.fault = function(method) return method == "PATCH" and fault or nil end
                local result = sync()
                assert.are.equal(0, result.sent)
                assert.are.equal(0, result.downloaded)
                assert.are.same({ fileName(1) }, device.files())
                assert.are.same({ [id(1)] = { status = "completed" } }, account().queue)
            end
            server.fault = function() end
            assert.are.equal(1, sync().removed)
        end)

        it("are reported once, so reopening one in another app sticks", function()
            server:add(1)
            sync()
            device.open = article(1).path
            device.finished[device.open] = true
            sync()
            assert.are.equal("completed", server.articles[1].status)

            server.articles[1].status = "unread"
            sync()
            assert.are.equal("unread", server.articles[1].status)
            assert.are.equal(1, server:count("PATCH", "."))
        end)

        it("are not sent when the user takes it back before the sync", function()
            server:add(1)
            sync()
            store:noteFinished(account(), id(1), true)
            sync()
            assert.are.equal(0, server:count("PATCH", "."))
            assert.are.same({}, account().queue)
        end)

        it("don't come back from the archive", function()
            server:add(1)
            sync()
            device.open = article(1).path
            store:toggleArchive(account(), id(1))
            sync()
            device.finished[device.open] = true
            sync()
            assert.are.equal("archived", server.articles[1].status)
        end)
    end)

    describe("the queue", function()
        before_each(function()
            for number = 1, 3 do server:add(number) end
            sync()
        end)

        it("sends only the latest value for each article and field", function()
            store:toggleFavourite(account(), id(1))
            store:toggleFavourite(account(), id(1))
            store:toggleFavourite(account(), id(1))
            store:toggleArchive(account(), id(1))
            sync()
            assert.are.equal(1, server:count("PATCH", "."))
            assert.is_true(server.articles[1].is_favorite)
            assert.are.equal("archived", server.articles[1].status)
            assert.are.same({}, account().queue)
            assert.are.same({ fileName(2), fileName(3) }, device.files())
        end)

        it("takes an article off again when archiving is undone", function()
            store:toggleArchive(account(), id(1))
            assert.is_false(store:toggleArchive(account(), id(1)))
            sync()
            assert.are.equal(0, server:count("PATCH", "."))
        end)

        it("survives a restart", function()
            store:toggleFavourite(account(), id(1))
            store:toggleArchive(account(), id(2))
            store:noteFinished(account(), id(3), true)
            restart()
            device.finished[article(3).path] = true
            local result = sync()
            assert.are.equal(3, result.sent)
            assert.is_true(server.articles[1].is_favorite)
            assert.are.equal("archived", server.articles[2].status)
            assert.are.equal("completed", server.articles[3].status)
        end)

        it("shows a queued favourite rather than the one in the list", function()
            store:toggleFavourite(account(), id(1))
            server.fault = failFor(1, { 500, { error = "internal" } })
            sync()
            assert.is_true(article(1).is_favorite)
            server.fault = function() end
            sync()
            server.articles[1].is_favorite = false
            sync()
            assert.is_false(article(1).is_favorite)
        end)

        it("keeps only what failed for now, and doesn't let one entry block the rest", function()
            store:toggleFavourite(account(), id(1))
            store:toggleFavourite(account(), id(2))
            store:toggleFavourite(account(), id(3))
            server.fault = function(method, path)
                if method ~= "PATCH" then return end
                if path:find(id(1), 1, true) then return { 500, { error = "internal" } } end
                if path:find(id(2), 1, true) then return { 400, { error = "bad_request" } } end
            end
            local result = sync()
            assert.are.equal(1, result.sent)
            assert.are.equal(2, #result.failures)
            assert.is_nil(result.stopped)
            assert.are.same({ [id(1)] = { is_favorite = true } }, account().queue)
        end)

        it("drops a change to an article that is no longer in Cairn", function()
            store:toggleFavourite(account(), id(1))
            table.remove(server.articles, 1)
            local result = sync()
            assert.are.same({}, account().queue)
            assert.are.same({}, result.failures)
            assert.are.equal(1, result.removed)
        end)

        it("keeps a change made while the entry is being sent", function()
            store:toggleFavourite(account(), id(1))
            server.fault = function(method)
                if method == "PATCH" and server:count("PATCH", ".") == 1 then
                    store:toggleFavourite(account(), id(1))
                    store:toggleArchive(account(), id(1))
                end
            end
            sync()
            assert.is_true(server.articles[1].is_favorite)
            assert.are.same({ [id(1)] = { is_favorite = false, status = "archived" } }, account().queue)
            sync()
            assert.is_false(server.articles[1].is_favorite)
            assert.are.equal("archived", server.articles[1].status)
        end)
    end)

    describe("cancelling", function()
        it("keeps what is done and leaves the rest for the next sync", function()
            for number = 1, 3 do server:add(number) end
            local downloads = 0
            device.on_progress = function(step)
                if step == "download" then downloads = downloads + 1 end
                if downloads == 2 then device.cancel_at = "download" end
            end
            local result = sync()
            assert.are.equal("cancelled", result.stopped.kind)
            assert.are.equal(1, result.downloaded)
            assert.are.equal(2, result.remaining)
            assert.are.same({ fileName(1) }, device.files())

            restart()
            device.cancel_at, device.on_progress = nil, nil
            assert.are.equal(2, sync().downloaded)
        end)

        it("before the list is complete changes nothing", function()
            server:add(1)
            sync()
            server.articles[1].status = "completed"
            store:toggleFavourite(account(), id(1))
            for _, step in ipairs({ "send", "list" }) do
                device.cancel_at = step
                assert.are.equal("cancelled", sync().stopped.kind)
                assert.are.same({ fileName(1) }, device.files())
            end
        end)
    end)

    describe("sessions", function()
        it("refreshes an expired access token and carries on", function()
            server:add(1)
            server:expireAccessToken()
            assert.are.equal(1, sync().downloaded)
            assert.are.equal(1, server:count("POST", "refresh"))
        end)

        it("refreshes in the middle of downloading", function()
            for number = 1, 3 do server:add(number) end
            device.on_progress = function(step)
                if step == "download" then server:expireAccessToken() end
            end
            assert.are.equal(3, sync().downloaded)
        end)

        it("saves the new refresh token before using the new access token", function()
            server:expireAccessToken()
            local saved
            server.fault = function(_, path)
                if path:find("list=reads", 1, true) and server.serial == 2 then
                    saved = settings.read().session.refresh_token
                end
            end
            sync()
            assert.are.equal("refresh-2", saved)
        end)

        it("retries a refresh that got no reply", function()
            server:add(1)
            server:expireAccessToken()
            server.fault = function(_, path)
                if path:find("refresh", 1, true) and server:count("POST", "refresh") < 3 then return "offline" end
            end
            assert.are.equal(1, sync().downloaded)
        end)

        it("stay signed in when the refresh fails for any reason but a 401 from Cairn", function()
            local faults = {
                "offline",
                { 500, { error = "internal" } },
                { 429, { error = "rate_limited" } },
                { 401, "<html>Proxy login</html>" },
                { 200, "<html>Wi-Fi login</html>" },
                { 200, '{ "data": null }' },
            }
            for _, fault in ipairs(faults) do
                server:expireAccessToken()
                server.fault = function(_, path) return path:find("refresh", 1, true) and fault or nil end
                assert.are.equal("network", sync().stopped.kind)
                assert.are.equal("refresh-1", store:session().refresh_token)
            end
            server.fault = function() end
            assert.is_nil(sync().stopped)
        end)

        it("end when Cairn rejects the refresh token, keeping articles and queue", function()
            for number = 1, 5 do server:add(number) end
            sync()
            server:add(6)
            store:toggleFavourite(account(), id(1))
            server:revokeSession()
            assert.are.equal("session", sync().stopped.kind)
            assert.are.equal(1, server:count("POST", "refresh"))
            assert.is_nil(settings.read().session)
            assert.are.equal(5, #device.files())

            assert(api:signIn("alice@example.com", "right"))
            local result = sync()
            assert.are.equal(1, result.sent)
            assert.are.equal(1, result.downloaded)
            assert.is_true(server.articles[1].is_favorite)
        end)

        it("stop the sync when they end in the middle of downloading", function()
            for number = 1, 5 do server:add(number) end
            local downloads = 0
            device.on_progress = function(step)
                if step == "download" then downloads = downloads + 1 end
                if downloads == 3 then server:revokeSession() end
            end
            local result = sync()
            assert.are.equal("session", result.stopped.kind)
            assert.are.equal(2, #device.files())
            assert.are.equal(3, result.remaining)
        end)

        it("never store the password", function()
            assert.is_nil(require("dkjson").encode(settings.read()):find("right", 1, true))
        end)

        it("fail to start with a wrong password", function()
            store:set("session", nil)
            local ok, err = api:signIn("alice@example.com", "wrong")
            assert.is_nil(ok)
            assert.are.equal(401, err.code)
            assert.is_nil(store:session())
        end)

        it("fail to start on a reply without data", function()
            store:set("session", nil)
            server.fault = function() return { 200, '{ "data": null }' } end
            local ok, err = api:signIn("alice@example.com", "right")
            assert.is_nil(ok)
            assert.are.equal("server", err.kind)
        end)

        it("end on this device even if signing out can't reach Cairn", function()
            server.fault = function() return "offline" end
            api:signOut()
            assert.is_nil(settings.read().session)
        end)
    end)

    describe("when the device is full", function()
        before_each(function()
            for number = 1, 3 do server:add(number) end
            store:set("limit", 2)
            sync()
        end)

        it("the saved data stays intact and changes are kept for the next save", function()
            local before = settings.read()
            settings.setBroken(true)
            store:toggleFavourite(account(), id(1))
            store:noteFinished(account(), id(2), true)
            assert.is_true(store.unsaved)
            assert.are.same(before, settings.read())

            settings.setBroken(false)
            assert.is_true(store:flush())
            restart()
            assert.are.same({ [id(1)] = { is_favorite = true }, [id(2)] = { status = "completed" } }, account().queue)
        end)

        it("the sync stops with a file error before it sends anything, and recovers", function()
            settings.setBroken(true)
            store:toggleFavourite(account(), id(1))
            local requests = #server.requests
            assert.are.equal("file", sync().stopped.kind)
            assert.are.equal(requests, #server.requests)
            settings.setBroken(false)
            local result = sync()
            assert.is_nil(result.stopped)
            assert.are.equal(1, result.sent)
            assert.are.equal(1, result.downloaded)
        end)

        it("a refreshed session stays usable", function()
            server:expireAccessToken()
            settings.setBroken(true)
            assert.are.equal("file", sync().stopped.kind)
            settings.setBroken(false)
            assert.is_nil(sync().stopped)
            assert.are.equal(1, server:count("POST", "refresh"))
            assert.are.equal("refresh-2", settings.read().session.refresh_token)
        end)

        it("a change that is sent while saving starts to fail isn't followed by more", function()
            store:toggleFavourite(account(), id(1))
            store:toggleFavourite(account(), id(2))
            server.fault = function(method)
                if method == "PATCH" and server:count("PATCH", ".") == 1 then settings.setBroken(true) end
            end
            assert.are.equal("file", sync().stopped.kind)
            assert.are.equal(1, server:count("PATCH", "."))
        end)

        it("no download is left without a record of it", function()
            server.fault = function(_, path)
                if path:find("/epub", 1, true) then settings.setBroken(true) end
            end
            assert.are.equal("file", sync().stopped.kind)
            assert.are.equal(2, #device.files())
        end)

        it("a small article that doesn't fit is a file error", function()
            if not lfs.attributes("/dev/full") then pending("needs /dev/full") end
            local ok, err = api:download(id(1), "/dev/full")
            assert.is_nil(ok)
            assert.are.equal("file", err.kind)
        end)

        it("a save that fails halfway is noticed", function()
            if not lfs.attributes("/dev/full") then pending("needs /dev/full") end
            local before = settings.read()
            assert(lfs.link("/dev/full", settings.path .. ".new", true))
            assert.is_false(store:set("limit", 5))
            assert.are.same(before, settings.read())
        end)
    end)

    describe("another account", function()
        it("doesn't send the first one's changes or touch its files", function()
            server:add(1)
            server:add(2)
            sync()
            local first_path = article(1).path
            store:toggleFavourite(account(), id(1))
            api:signOut()

            -- Bob has one of the same articles: Cairn shares content between users.
            server.user_id = helper.BOB
            server.articles = {}
            server:add(1)
            assert(api:signIn("bob@example.com", "right"))
            local result = sync()
            assert.are.equal(0, result.sent)
            assert.are.equal(0, result.removed)
            assert.are.equal(1, result.downloaded)
            assert.are_not.equal(first_path, article(1).path)

            server.articles[1].status = "completed"
            assert.are.equal(1, sync().removed)
            assert.are.same({ fileName(1), fileName(2) }, device.files())

            -- Changes to Alice's articles stay hers, whoever is signed in.
            local found, found_id, owner = store:find(first_path)
            assert.are.equal("Article 1", found.title)
            store:toggleArchive(owner, found_id)
            assert.are.equal(0, sync().sent)

            api:signOut()
            server.user_id = helper.ALICE
            server.articles = {}
            server:add(1)
            server:add(2)
            assert(api:signIn("alice@example.com", "right"))
            result = sync()
            assert.are.equal(1, result.sent)
            assert.are.equal("archived", server.articles[1].status)
            assert.is_true(server.articles[1].is_favorite)
            assert.are.same({ fileName(2) }, device.files())
        end)
    end)
end)
