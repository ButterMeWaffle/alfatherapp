import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { commands, configFor, normalizeSettings } from "./settings.mjs";
import { sendCommand } from "./simulator.mjs";
import { runInNewContext } from "node:vm";

test("canvas defaults match the configuration used when no settings are provided", async () => {
    const html = await readFile(new URL("./index.html", import.meta.url), "utf8");
    const settings = normalizeSettings();
    for (const [id, value] of [["display", settings.display], ["dpi", String(settings.dpi)]]) {
        const select = html.match(new RegExp(`<select id="${id}">([\\s\\S]*?)</select>`))?.[1];
        assert.ok(select, `Missing ${id} selector`);
        assert.match(select, new RegExp(`<option value="${value}" selected>`));
    }
    const config = configFor();
    assert.match(config, /resolution = 1280x720\n/);
    assert.match(config, /dpi = 200\n/);
    assert.match(configFor({ display: "480p", dpi: 160 }), /resolution = 800x480[\s\S]*dpi = 160\n/);
});

test("wide preset uses the supported 720p stream and cropped margins", () => {
    const config = configFor({ display: "wide", dpi: 200, input: "rotary", instrumentCluster: true });
    assert.match(config, /resolution = 1280x720\nmarginheight = 220\ncropmargins = true/);
    assert.match(config, /dpi = 200\nnormalizedpi = false\ninputmode = rotary\ninstrumentcluster = true/);
});

test("restriction modes send a consistent vehicle state with all required sensors enabled", () => {
    for (const display of ["480p", "720p", "1080p", "wide"]) {
        const sensors = configFor({ display }).split("[sensors]\n")[1];
        for (const sensor of ["driving_status", "speed", "gear", "parking_brake"]) {
            assert.match(sensors, new RegExp(`^${sensor} = true$`, "m"));
        }
    }
    assert.equal(commands.unrestricted, "speed 0; gear 101; parking_brake true; restrict none");
    assert.equal(commands.restricted, "parking_brake false; gear 100; speed 10; restrict all");
});

test("rejects unknown settings and values, including injected config", () => {
    assert.throws(() => normalizeSettings({ display: "720p\nresolution=other" }), /Invalid simulator setting/);
    assert.throws(() => normalizeSettings({ extra: true }), /Invalid simulator setting/);
    assert.throws(() => normalizeSettings({ dpi: "160" }), /Invalid simulator setting/);
});

test("rejects unknown debug commands and commands without a running simulator", async () => {
    await assert.rejects(sendCommand("quit"), /Unknown simulator command/);
    await assert.rejects(sendCommand("home"), /Start the Desktop Head Unit/);
});

test("restriction switch sends both modes, reflects requests and restores state after failure", async () => {
    const html = await readFile(new URL("./index.html", import.meta.url), "utf8");
    const elements = new Map();
    const element = (id) => {
        if (!elements.has(id)) elements.set(id, { textContent: "", checked: false, addEventListener(event, handler) { this[event] = handler; } });
        return elements.get(id);
    };
    const sent = [];
    let restrictions = null;
    let fail = false;
    const context = {
        document: { getElementById: element, querySelectorAll: () => [] },
        fetch: async (action, options) => {
            if (action === "command") {
                const name = JSON.parse(options.body).name;
                sent.push(name);
                if (fail) return { ok: false, json: async () => ({ error: "Simulator disconnected" }) };
                restrictions = name === "restricted";
            }
            return { ok: true, json: async () => action === "status"
                ? { running: true, dhuFound: true, devices: [], requestedRestrictions: restrictions }
                : { message: "Request sent" } };
        },
    };
    runInNewContext(html.match(/<script>([\s\S]*?)<\/script>/)[1], context);
    await runInNewContext("refresh()", context);
    assert.equal(element("restrictions").indeterminate, true);
    element("restrictions").checked = true;
    await element("restrictions").change();
    assert.equal(element("restrictions-state").textContent, "ON requested");
    element("restrictions").checked = false;
    await element("restrictions").change();
    assert.equal(element("restrictions-state").textContent, "OFF requested");
    fail = true;
    element("restrictions").checked = true;
    await element("restrictions").change();
    assert.equal(element("restrictions").checked, false);
    assert.equal(element("message").textContent, "Simulator disconnected");
    assert.deepEqual(sent, ["restricted", "unrestricted", "restricted"]);
});
