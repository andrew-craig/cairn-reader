describe("_meta.lua", function()
    setup(function()
        -- KOReader provides gettext at runtime.
        package.preload["gettext"] = function()
            return function(text) return text end
        end
    end)

    teardown(function()
        package.preload["gettext"] = nil
        package.loaded["gettext"] = nil
    end)

    it("has the name and description KOReader shows in its plugin list", function()
        local meta = dofile("cairn.koplugin/_meta.lua")
        assert.are.equal("Cairn", meta.fullname)
        assert.are.equal("string", type(meta.description))
    end)
end)
