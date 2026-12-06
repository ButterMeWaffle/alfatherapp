import { spawn, execFile as execFileCallback } from "node:child_process";
import { access, mkdtemp, rm, writeFile } from "node:fs/promises";
import { homedir, tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { promisify } from "node:util";
import { commands, configFor, normalizeSettings } from "./settings.mjs";

const execFile = promisify(execFileCallback);
let child;
let busy = false;
let lastExit = null;
let runningSettings = null;
let requestedRestrictions = null;

async function findDhu() {
    const roots = [process.env.ANDROID_HOME, process.env.ANDROID_SDK_ROOT];
    if (process.platform === "win32") roots.push(join(process.env.LOCALAPPDATA || join(homedir(), "AppData", "Local"), "Android", "Sdk"));
    else if (process.platform === "darwin") roots.push(join(homedir(), "Library", "Android", "sdk"));
    else roots.push(join(homedir(), "Android", "Sdk"));
    for (const root of roots.filter(Boolean)) {
        const path = join(root, "extras", "google", "auto", process.platform === "win32" ? "desktop-head-unit.exe" : "desktop-head-unit");
        try { await access(path); return path; } catch (error) { if (error.code !== "ENOENT") throw error; }
    }
    return null;
}

async function adb(...args) {
    try {
        return (await execFile("adb", args, { timeout: 10000, maxBuffer: 1024 * 1024, windowsHide: true })).stdout;
    } catch (error) {
        if (error.code === "ENOENT") throw new Error("adb was not found on PATH. Install Android SDK Platform Tools and add it to PATH.");
        throw new Error(`adb failed: ${(error.stderr || error.message).trim()}`);
    }
}

async function devices() {
    const output = await adb("devices");
    return output.split(/\r?\n/).slice(1).map((line) => line.trim().split(/\s+/))
        .filter((parts) => parts.length >= 2).map(([serial, state]) => ({ serial, state }));
}

export async function status() {
    const path = await findDhu();
    try {
        return { dhuFound: !!path, running: !!child, devices: await devices(), lastExit, runningSettings, requestedRestrictions };
    } catch (error) {
        return { dhuFound: !!path, running: !!child, devices: [], lastExit, runningSettings, requestedRestrictions, adbError: error.message };
    }
}

export async function start(input = {}) {
    const settings = normalizeSettings(input);
    if (busy) throw new Error("A simulator operation is already in progress.");
    if (child) throw new Error("The Desktop Head Unit is already running in this session.");
    busy = true;
    try {
        const path = await findDhu();
        if (!path) throw new Error("Desktop Head Unit not found. Install it through Android Studio SDK Manager or set ANDROID_HOME.");
        const connected = await devices();
        const ready = connected.filter((device) => device.state === "device");
        if (ready.length !== 1) throw new Error("Connect and authorize exactly one Android device with USB debugging enabled.");
        const serial = ready[0].serial;
        const forwards = await adb("forward", "--list");
        const existing = forwards.split(/\r?\n/).map((line) => line.trim().split(/\s+/))
            .find((fields) => fields[1] === "tcp:5277");
        if (existing && (existing[0] !== serial || existing[2] !== "tcp:5277")) {
            throw new Error("Local port 5277 is already forwarded elsewhere. Resolve the existing ADB forward before starting.");
        }
        if (!existing) await adb("-s", serial, "forward", "--no-rebind", "tcp:5277", "tcp:5277");
        const configDir = await mkdtemp(join(tmpdir(), "copilot-android-auto-"));
        let process;
        try {
            const configPath = join(configDir, "headunit.ini");
            await writeFile(configPath, configFor(settings), { flag: "wx" });
            process = spawn(path, ["-c", configPath], { cwd: dirname(path), stdio: ["pipe", "ignore", "ignore"], windowsHide: false });
            await new Promise((resolve, reject) => {
                process.once("spawn", resolve);
                process.once("error", reject);
            });
        } catch (error) {
            await rm(configDir, { recursive: true, force: true });
            throw error;
        }
        child = process;
        runningSettings = settings;
        requestedRestrictions = null;
        lastExit = null;
        process.on("error", (error) => { lastExit = `Simulator error: ${error.message}`; });
        process.on("exit", (code, signal) => {
            if (child === process) {
                child = undefined;
                runningSettings = null;
                requestedRestrictions = null;
            }
            lastExit = `Simulator exited (${signal || `code ${code}`}).`;
            rm(configDir, { recursive: true, force: true }).catch((error) => {
                lastExit = `Could not remove temporary simulator configuration: ${error.message}`;
            });
        });
        process.stdin.on("error", () => {});
        return { running: true, message: "Desktop Head Unit started. Unlock the phone and accept any prompts." };
    } finally {
        busy = false;
    }
}

export async function sendCommand(name) {
    if (busy) throw new Error("A simulator operation is already in progress.");
    if (typeof name !== "string" || !Object.hasOwn(commands, name)) throw new Error("Unknown simulator command.");
    if (!child || !child.stdin.writable) throw new Error("Start the Desktop Head Unit before sending a debug command.");
    await new Promise((resolve, reject) => child.stdin.write(`${commands[name]}\n`, (error) => error ? reject(error) : resolve()));
    if (name === "restricted" || name === "unrestricted") {
        requestedRestrictions = name === "restricted";
        return { message: `Driving restrictions ${requestedRestrictions ? "ON" : "OFF"} requested. The DHU does not confirm the applied state.` };
    }
    return { message: "Debug command sent to the Desktop Head Unit." };
}

export async function stop() {
    if (busy) throw new Error("A simulator operation is already in progress.");
    if (!child) return { running: false, message: "No simulator started by this extension is running." };
    busy = true;
    try {
        const process = child;
        await new Promise((resolve, reject) => {
            const timer = setTimeout(() => {
                if (!process.kill()) reject(new Error("Could not stop the Desktop Head Unit."));
            }, 3000);
            process.once("exit", () => { clearTimeout(timer); resolve(); });
            process.stdin.write("quit\n");
        });
        return { running: false, message: "Desktop Head Unit stopped. The ADB forward was left in place." };
    } finally {
        busy = false;
    }
}
