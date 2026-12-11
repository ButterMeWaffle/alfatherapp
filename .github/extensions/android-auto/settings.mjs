export const defaults = {
    display: "720p",
    dpi: 200,
    normalizeDpi: false,
    input: "touch",
    instrumentCluster: false,
    playbackStatus: false,
};

const displays = {
    "480p": { resolution: "800x480", marginheight: 0 },
    "720p": { resolution: "1280x720", marginheight: 0 },
    "1080p": { resolution: "1920x1080", marginheight: 0 },
    "wide": { resolution: "1280x720", marginheight: 220 },
};

export const commands = {
    home: "keycode home",
    back: "keycode back",
    day: "day",
    night: "night",
    unrestricted: "speed 0; gear 101; parking_brake true; restrict none",
    restricted: "parking_brake false; gear 100; speed 10; restrict all",
    microphone: "mic begin",
    videoFocus: "focus video toggle",
    audioFocus: "focus audio toggle",
};

export const settingsSchema = {
    type: "object",
    properties: {
        display: { type: "string", enum: Object.keys(displays) },
        dpi: { type: "integer", enum: [160, 200, 240] },
        normalizeDpi: { type: "boolean" },
        input: { type: "string", enum: ["touch", "rotary", "hybrid"] },
        instrumentCluster: { type: "boolean" },
        playbackStatus: { type: "boolean" },
    },
    additionalProperties: false,
};

export function normalizeSettings(input = {}) {
    if (!input || typeof input !== "object" || Array.isArray(input)) throw new Error("Invalid simulator settings.");
    for (const [key, value] of Object.entries(input)) {
        const rule = settingsSchema.properties[key];
        if (!rule || (rule.type === "integer" ? !Number.isInteger(value) : typeof value !== rule.type) ||
            (rule.enum && !rule.enum.includes(value))) throw new Error(`Invalid simulator setting: ${key}.`);
    }
    return { ...defaults, ...input };
}

export function configFor(settings) {
    const config = normalizeSettings(settings);
    const display = displays[config.display];
    return `[general]
resolution = ${display.resolution}
marginheight = ${display.marginheight}
cropmargins = ${display.marginheight > 0}
dpi = ${config.dpi}
normalizedpi = ${config.normalizeDpi}
inputmode = ${config.input}
instrumentcluster = ${config.instrumentCluster}
playbackstatus = ${config.playbackStatus}

[sensors]
driving_status = true
speed = true
gear = true
parking_brake = true
`;
}
