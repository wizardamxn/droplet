#!/usr/bin/env node
// Live theme editing for the Droplet launcher.
// Save a file in the themes folder, and the phone shows the change.
//
//   node droplet.mjs                 watch every theme
//   node droplet.mjs monsoon         send Monsoon now, then keep watching
//   node droplet.mjs switches        let Droplet switch location, battery saver, and Wi-Fi and Bluetooth if the phone blocks them
//                                    ("switches off" undoes it, "switches report" shows what the phone says)
//   node droplet.mjs new mytheme     copy Monsoon into a new theme (add "from daylight" to copy that instead)

import { execFile } from 'node:child_process'
import { cpSync, existsSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs'
import { connect } from 'node:net'
import { homedir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const themes = join(here, 'themes')
const windows = process.platform === 'win32'
const SENT = /\.(json|glsl|webp|png|jpe?g|ttf|otf|txt)$/i
const SAFE = /^[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}$/
const wait = (ms) => new Promise((done) => setTimeout(done, ms))
const time = () => new Date().toLocaleTimeString()

class Problem extends Error {}

// ---- adb ----

function findAdb() {
  if (process.env.DROPLET_ADB) return process.env.DROPLET_ADB
  const name = windows ? 'adb.exe' : 'adb'
  const sdks = [process.env.ANDROID_HOME, process.env.ANDROID_SDK_ROOT]
  if (process.env.LOCALAPPDATA) sdks.push(join(process.env.LOCALAPPDATA, 'Android', 'Sdk'))
  sdks.push(join(homedir(), 'Library', 'Android', 'sdk'), join(homedir(), 'Android', 'Sdk'))
  const places = [here, ...sdks.filter(Boolean)].map((p) => join(p, 'platform-tools', name))
  return places.find((p) => existsSync(p)) ?? name
}

const adbPath = findAdb()

function adb(...args) {
  return new Promise((done, fail) => {
    execFile(adbPath, args, { timeout: 20000, windowsHide: true }, (error, out, err) => {
      if (error?.code === 'ENOENT') {
        fail(new Problem('adb was not found. Put the "platform-tools" folder next to droplet.mjs. README.md says where to get it.'))
      } else if (error) {
        fail(new Problem((err || error.message).trim()))
      } else done(out)
    })
  })
}

async function phone() {
  const rows = (await adb('devices')).split(/\r?\n/).slice(1).map((r) => r.trim().split(/\s+/)).filter((r) => r.length >= 2)
  const ready = rows.filter((r) => r[1] === 'device')
  if (ready.length === 1) return ready[0][0]
  if (ready.length > 1) throw new Problem('More than one phone is connected. Unplug the others.')
  if (rows.some((r) => r[1] === 'unauthorized')) throw new Problem('Unlock the phone and tap Allow on the USB debugging question.')
  throw new Problem('No phone found. Connect it by USB and turn on USB debugging.')
}

let port = 0
async function openPort() {
  const id = await phone()
  port = Number((await adb('-s', id, 'forward', 'tcp:0', 'localabstract:droplet-live')).trim())
  if (!port) throw new Problem('adb did not open a connection. Update your platform-tools.')
}

// ---- sending ----

function read(theme) {
  const folder = join(themes, theme)
  return readdirSync(folder)
    .filter((name) => SENT.test(name) && SAFE.test(name) && statSync(join(folder, name)).isFile())
    .map((name) => ({ name, bytes: readFileSync(join(folder, name)) }))
}

function exchange(theme, files) {
  return new Promise((done, fail) => {
    const socket = connect(port, '127.0.0.1')
    let answer = ''
    socket.setTimeout(20000, () => socket.destroy(new Error('timeout')))
    socket.on('connect', () => {
      const list = files.map((f) => ({ name: f.name, size: f.bytes.length }))
      socket.write(JSON.stringify({ theme, files: list }) + '\n')
      for (const f of files) socket.write(f.bytes)
    })
    socket.on('data', (d) => (answer += d))
    socket.on('error', fail)
    socket.on('close', () => {
      try {
        done(JSON.parse(answer))
      } catch {
        fail(new Error('no answer'))
      }
    })
  })
}

async function send(theme) {
  const files = read(theme)
  for (let attempt = 1; ; attempt++) {
    try {
      if (!port) await openPort()
      return await exchange(theme, files)
    } catch (e) {
      if (e instanceof Problem) throw e
      // The cable may have been unplugged since last time, so set up the connection once more.
      port = 0
      if (attempt === 2) throw new Problem('The phone did not answer. Open the Droplet home screen, then save again.')
    }
  }
}

async function show(theme) {
  try {
    const { ok, message } = await send(theme)
    console.log(`${time()}  ${ok ? 'OK     ' : 'PROBLEM'}  ${message}`)
  } catch (e) {
    if (!(e instanceof Problem) && e.code !== 'ENOENT') throw e
    console.log(`${time()}  PROBLEM  ${e.message}`)
  }
}

// ---- watching ----

const list = () =>
  readdirSync(themes, { withFileTypes: true }).filter((d) => d.isDirectory() && SAFE.test(d.name)).map((d) => d.name)

/** A short text that changes whenever a file in the theme changes. */
function mark(theme) {
  const folder = join(themes, theme)
  try {
    return readdirSync(folder)
      .filter((n) => SENT.test(n))
      .map((n) => {
        const s = statSync(join(folder, n))
        return `${n}:${s.size}:${s.mtimeMs}`
      })
      .join('|')
  } catch {
    return null // A file is being replaced right now.
  }
}

async function watch(first) {
  const seen = new Map(list().map((t) => [t, mark(t)]))
  if (first) await show(first)
  console.log(`\nWatching ${themes}\nSave a file and the phone updates. Press Ctrl+C to stop.\n`)
  for (;;) {
    await wait(200)
    for (const theme of list()) {
      let now = mark(theme)
      if (now === null || now === seen.get(theme)) continue
      // Editors can save in several steps. Go on when the files have been quiet for a moment.
      for (;;) {
        await wait(120)
        const again = mark(theme)
        if (again === now) break
        now = again
      }
      seen.set(theme, now)
      if (now) await show(theme)
    }
  }
}

function create(name, from) {
  if (!SAFE.test(name)) throw new Problem('Use only letters, numbers, - and _ in the name.')
  if (!list().includes(from)) throw new Problem(`There is no theme called "${from}". Themes: ${list().join(', ')}`)
  const folder = join(themes, name)
  if (existsSync(folder)) throw new Problem(`The theme "${name}" already exists.`)
  cpSync(join(themes, from), folder, { recursive: true })
  const file = join(folder, 'theme.json')
  const text = readFileSync(file, 'utf8')
  writeFileSync(file, text.replace(/("name"\s*:\s*)"[^"]*"/, (_, key) => key + JSON.stringify(name)))
  console.log(`Made ${folder}\nStart it with: node droplet.mjs ${name}`)
}

/** Copies the helper to the phone and lets it do its work there. */
async function switches(job) {
  const id = await phone()
  const there = '/data/local/tmp/droplet-switches.sh'
  await adb('-s', id, 'push', join(here, 'phone', 'switch-helper.sh'), there)
  await new Promise((done, fail) => {
    execFile(adbPath, ['-s', id, 'shell', 'sh', there, job], { timeout: 60000, windowsHide: true }, (error, out, err) => {
      process.stdout.write(out)
      if (error) process.exitCode = 1
      if (error && !out.trim()) fail(new Problem((err || error.message).trim()))
      else done()
    })
  })
}

const [first, second, third, fourth] = process.argv.slice(2)
try {
  if (first === 'new') {
    if (!second) throw new Problem('Give the new theme a name: node droplet.mjs new mytheme')
    create(second, third === 'from' && fourth ? fourth : 'monsoon')
  } else if (first === 'switches') {
    const jobs = { undefined: 'setup', off: 'stop', report: 'report' }
    if (!(second in jobs)) throw new Problem('Use: node droplet.mjs switches, switches off, or switches report')
    await switches(jobs[second])
  } else if (first && !list().includes(first)) {
    throw new Problem(`There is no theme called "${first}". Themes: ${list().join(', ')}`)
  } else {
    await watch(first)
  }
} catch (e) {
  if (!(e instanceof Problem)) throw e
  console.error(e.message)
  process.exitCode = 1
}
