import { execFileSync, spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { mkdirSync, mkdtempSync, readFileSync, rmSync, utimesSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { Readable } from 'node:stream'
import { exampleFor, HIGHER_LIMIT } from './book'

const JAR = '../backend/target/atlas.jar'
const JAVA = process.env.JAVA_HOME ? `${process.env.JAVA_HOME}/bin/java` : 'java'
const ORGANISATION = 'Example organisation'
const BOOK = 'Training mandate'

/** Starts everything on ports that are free with a new, empty database, and returns how to stop it. */
export default async function start() {
  const id = `atlas-e2e-${process.pid}`
  const password = randomBytes(16).toString('hex')
  const env = {
    ...process.env,
    ATLAS_DB_URL: '',
    ATLAS_DB_USER: 'atlas',
    ATLAS_DB_PASSWORD: password,
    ATLAS_OIDC_ISSUER: '',
    ATLAS_OIDC_CLIENT_ID: 'atlas',
    ATLAS_OIDC_CLIENT_SECRET: 'development',
    ATLAS_PORT: '0',
  }
  const docker = (...args: string[]) => execFileSync('docker', args, { stdio: ['ignore', 'ignore', 'inherit'], env })
  const atlas = (...args: string[]) =>
    execFileSync(JAVA, ['-jar', JAR, ...args], { env, stdio: ['ignore', 'pipe', 'pipe'] }) // What it said is part of the error if it fails.
  const stops: (() => void)[] = []
  const stop = () => stops.reverse().forEach((s) => s())
  try {
    docker('run', '-d', '--rm', '--name', `${id}-db`, '-e', 'POSTGRES_USER=atlas', '-e',
      `POSTGRES_PASSWORD=${password}`, '-p', '127.0.0.1::5432', 'postgres:17-alpine')
    stops.push(() => docker('stop', `${id}-db`))
    env.ATLAS_DB_URL = `jdbc:postgresql://127.0.0.1:${await published(`${id}-db`, 5432)}/atlas`
    docker('run', '-d', '--rm', '--name', `${id}-login`, '-e', 'JSON_CONFIG={"interactiveLogin":true}', '-p',
      '127.0.0.1::8080', 'ghcr.io/navikt/mock-oauth2-server:8.1.1')
    stops.push(() => docker('stop', `${id}-login`))
    env.ATLAS_OIDC_ISSUER = `http://localhost:${await published(`${id}-login`, 8080)}/atlas`
    await until(() => atlas('migrate'))
    // From here on with the account that a server should have.
    docker('exec', `${id}-db`, 'psql', '-qU', 'atlas', '-c',
      `create role atlas_server login password '${password}' in role atlas_app`)
    env.ATLAS_DB_USER = 'atlas_server'
    await until(() => ok(`${env.ATLAS_OIDC_ISSUER}/.well-known/openid-configuration`))

    atlas('register', ORGANISATION, BOOK)
    atlas('register', ORGANISATION, 'A quiet book') // Comes first by name, and needs nobody.
    atlas('grant', ORGANISATION, BOOK, 'olga', 'OPERATIONS')
    atlas('grant', ORGANISATION, BOOK, 'ana', 'ANALYST')
    atlas('grant', ORGANISATION, 'A quiet book', 'ana', 'ANALYST')
    atlas('grant', ORGANISATION, BOOK, 'rita', 'REVIEWER')
    atlas('register', ORGANISATION, 'Investigation book')
    atlas('grant', ORGANISATION, 'Investigation book', 'olga', 'OPERATIONS')
    atlas('grant', ORGANISATION, 'Investigation book', 'ana', 'ANALYST')
    atlas('grant', ORGANISATION, 'Investigation book', 'rita', 'REVIEWER')

    atlas('register', ORGANISATION, 'Approval book')
    for (const [who, role] of [['olga', 'OPERATIONS'], ['ana', 'ANALYST'], ['rita', 'REVIEWER'], ['mo', 'PORTFOLIO_MANAGER']] as const) {
      atlas('grant', ORGANISATION, 'Approval book', who, role)
    }

    const references = mkdtempSync(join(tmpdir(), 'atlas-references-'))
    stops.push(() => rmSync(references, { recursive: true }))
    const register = (book: string, set: { name: string; buffer: Buffer }[]) => {
      for (const kind of ['policy', 'calendar']) {
        const file = join(references, 'file.json')
        writeFileSync(file, set.find((f) => f.name === `${kind}.json`)!.buffer)
        atlas(`register-${kind}`, ORGANISATION, book, file)
      }
    }
    for (const name of ['policy', 'calendar']) {
      atlas(`register-${name}`, ORGANISATION, BOOK, `../example/batches/${name}.json`)
    }
    register('Approval book', exampleFor('Approval book'))
    register('Investigation book', exampleFor('Investigation book'))
    register('Investigation book', exampleFor('Investigation book', HIGHER_LIMIT))
    atlas('register', ORGANISATION, 'Scheduled book')
    register('Scheduled book', exampleFor('Scheduled book'))

    // Its policy is replaced while a run is under review.
    atlas('register', ORGANISATION, 'Method two book')
    register('Method two book', exampleFor('Method two book'))
    atlas('use-method', ORGANISATION, 'Method two book', '2', '2025-01-03')
    for (const [who, role] of [['olga', 'OPERATIONS'], ['ana', 'ANALYST'], ['rita', 'REVIEWER']] as const) {
      atlas('grant', ORGANISATION, 'Method two book', who, role)
    }
    atlas('register', ORGANISATION, 'Rules book')
    register('Rules book', exampleFor('Rules book'))
    for (const [who, role] of [['olga', 'OPERATIONS'], ['ana', 'ANALYST'], ['rita', 'REVIEWER'], ['mo', 'PORTFOLIO_MANAGER']] as const) {
      atlas('grant', ORGANISATION, 'Rules book', who, role)
    }
    atlas('register', ORGANISATION, 'Collected book')
    register('Collected book', exampleFor('Collected book'))
    atlas('register-source', ORGANISATION, '../example/sources/custodian.json', 'First person')
    for (const [who, role] of [['olga', 'OPERATIONS'], ['ana', 'ANALYST']] as const) {
      atlas('grant', ORGANISATION, 'Collected book', who, role)
    }
    atlas('register', ORGANISATION, 'Mapped book')
    register('Mapped book', exampleFor('Mapped book'))
    atlas('register-source', ORGANISATION, '../example/sources/order-system.json', 'First person')
    for (const name of ['activity', 'opening-positions', 'opening-cash', 'control-positions', 'control-cash']) {
      atlas('register-mapping', ORGANISATION, `../example/layouts/semicolon/${name}.mapping.json`, 'First person')
      atlas('activate-mapping', ORGANISATION, `semicolon-${name}`, '1', 'Invented sample', 'Second person')
    }
    for (const [who, role] of [['olga', 'OPERATIONS'], ['ana', 'ANALYST']] as const) {
      atlas('grant', ORGANISATION, 'Mapped book', who, role)
    }
    // Changing a mapping needs the role on every book of an organisation, so these two have one of their own.
    atlas('register', 'Second organisation', 'Edited book')
    for (const kind of ['policy', 'calendar']) {
      const file = join(references, 'file.json')
      writeFileSync(file, String(exampleFor('Edited book').find((f) => f.name === `${kind}.json`)!.buffer).replaceAll(ORGANISATION, 'Second organisation'))
      atlas(`register-${kind}`, 'Second organisation', 'Edited book', file)
    }
    atlas('register-source', 'Second organisation', '../example/sources/order-system.json', 'First person')
    for (const who of ['mia', 'noor']) atlas('grant', 'Second organisation', 'Edited book', who, 'OPERATIONS')
    // Rates as if they had been downloaded. It is turned off before the server starts, so the ECB is never asked.
    atlas('collect-rates', 'Second organisation', '2024-12-20')
    docker('exec', `${id}-db`, 'psql', '-qU', 'atlas', '-v', 'ON_ERROR_STOP=1', '-c', recordedRates())
    atlas('stop-rates', 'Second organisation')
    atlas('register', 'Third organisation', 'Named book')
    for (const kind of ['policy', 'calendar']) {
      const file = join(references, 'file.json')
      writeFileSync(file, String(exampleFor('Named book').find((f) => f.name === `${kind}.json`)!.buffer).replaceAll(ORGANISATION, 'Third organisation'))
      atlas(`register-${kind}`, 'Third organisation', 'Named book', file)
    }
    atlas('register-source', 'Third organisation', '../example/sources/custodian.json', 'First person')
    atlas('register-mapping', 'Third organisation', '../example/layouts/semicolon/control-positions.mapping.json', 'First person')
    atlas('activate-mapping', 'Third organisation', 'semicolon-control-positions', '1', 'Invented sample', 'Second person')
    for (const who of ['mia', 'noor']) atlas('grant', 'Third organisation', 'Named book', who, 'OPERATIONS')
    atlas('register', ORGANISATION, 'Rejected book')
    register('Rejected book', exampleFor('Rejected book'))
    for (const [who, role] of [['olga', 'OPERATIONS'], ['ana', 'ANALYST'], ['rita', 'REVIEWER']] as const) {
      atlas('grant', ORGANISATION, 'Rejected book', who, role)
    }
    process.env.ATLAS_CLI = JSON.stringify({ java: JAVA, jar: JAR, db: env.ATLAS_DB_URL, password })

    // Its files are years late, and one set in its inbox is broken.
    const inbox = mkdtempSync(join(tmpdir(), 'atlas-inbox-'))
    stops.push(() => rmSync(inbox, { recursive: true }))
    atlas('grant', ORGANISATION, 'Scheduled book', 'sam', 'ANALYST')
    mkdirSync(join(inbox, 'broken'))
    writeFileSync(join(inbox, 'broken', 'manifest.json'), '{}')
    const past = new Date(Date.now() - 600_000)
    utimesSync(join(inbox, 'broken', 'manifest.json'), past, past)
    utimesSync(join(inbox, 'broken'), past, past)
    atlas('schedule', ORGANISATION, 'Scheduled book', '../example/batches/calendar.json', '2025-01-08', 'PT6H', inbox)
    process.env.ATLAS_INBOX = inbox

    const server = spawn(JAVA, ['-jar', JAR, 'serve'], { env, stdio: ['ignore', 'pipe', 'inherit'] })
    stops.push(() => server.kill())
    process.env.ATLAS_URL = await listening(server.stdout)
    await until(() => ok(`${process.env.ATLAS_URL}/`))
  } catch (e) {
    stop()
    throw e
  }
  return stop
}

/** The recorded answer of the European Central Bank as rows, with one rate that was changed later for this test. */
function recordedRates() {
  const lines = readFileSync('../backend/src/test/resources/ecb/2024-12-20-to-2025-01-07.csv', 'utf8').trim().split('\n').slice(1)
  const row = (n: number, day: string, quote: string, rate: string, version: number) =>
    `select organisation_id, id, ${n}, 'ECB', date '${day}', 'EUR', '${quote}', ${rate}, ${version} from d`
  const rows = lines.map((l) => l.split(',')).map((f, n) => row(n + 1, f[6]!, f[2]!, f[7]!, 1))
  return `with j as (insert into job (organisation_id, kind, state, rate_collection_id, from_day, to_day, planned_at)
      select organisation_id, 'RATES', 'SUCCEEDED', id, '2024-12-20', '2025-01-07', now() from rate_collection returning *),
    f as (insert into source_file (organisation_id, sha256, content)
      select organisation_id, encode(sha256('recorded'), 'hex'), 'recorded' from j returning *),
    d as (insert into fx_download (organisation_id, job_position, address, sha256, asked_at, answered_at)
      select j.organisation_id, j.queue_position, 'recorded', f.sha256, now(), now() from j, f returning *)
    insert into fx_observation (organisation_id, download_id, row_number, provider, session, base_ccy, quote_ccy, rate, version)
    ${[...rows, row(18, '2025-01-03', 'USD', '1.0300', 2)].join(' union all ')}`
}

/** The port Docker chose. Choosing one here first would let another program take it in between. */
async function published(container: string, port: number): Promise<string> {
  let chosen = ''
  await until(() => {
    // Empty for a moment after the container starts.
    const answer = execFileSync('docker', ['port', container, String(port)], { encoding: 'utf8' })
    chosen = /:(\d+)\s*$/.exec(answer)?.[1] ?? ''
    if (!chosen) throw new Error(`Docker has not published port ${port} of ${container}`)
  })
  return chosen
}

/** The address the server prints once it has a port. */
async function listening(output: Readable): Promise<string> {
  let text = ''
  for await (const chunk of output) {
    text += String(chunk)
    const url = /"url" : "([^"]+)"/.exec(text)?.[1]
    if (url) return url
  }
  throw new Error('The server stopped before it was listening')
}

async function ok(url: string) {
  const response = await fetch(url)
  if (!response.ok) throw new Error(`${url} answered ${response.status}. Was the jar built after the frontend?`)
}

async function until(attempt: () => unknown) {
  for (let i = 0; ; i++) {
    try {
      await attempt()
      return
    } catch (e) {
      if (i === 40) throw e
      await new Promise((r) => setTimeout(r, 500))
    }
  }
}
