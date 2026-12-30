import { execFileSync, spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { createServer, type AddressInfo } from 'node:net'

const JAR = '../backend/target/atlas.jar'
const JAVA = process.env.JAVA_HOME ? `${process.env.JAVA_HOME}/bin/java` : 'java'
const ORGANISATION = 'Example organisation'
const BOOK = 'Training mandate'

/** Starts everything on free ports with a new, empty database, and returns how to stop it. */
export default async function start() {
  const id = `atlas-e2e-${process.pid}`
  const [db, login, web] = await Promise.all([freePort(), freePort(), freePort()])
  const password = randomBytes(16).toString('hex')
  const env = {
    ...process.env,
    ATLAS_DB_URL: `jdbc:postgresql://127.0.0.1:${db}/atlas`,
    ATLAS_DB_USER: 'atlas',
    ATLAS_DB_PASSWORD: password,
    ATLAS_OIDC_ISSUER: `http://localhost:${login}/atlas`,
    ATLAS_OIDC_CLIENT_ID: 'atlas',
    ATLAS_OIDC_CLIENT_SECRET: 'development',
    ATLAS_PORT: String(web),
  }
  const docker = (...args: string[]) => execFileSync('docker', args, { stdio: ['ignore', 'ignore', 'inherit'], env })
  const atlas = (...args: string[]) =>
    execFileSync(JAVA, ['-jar', JAR, ...args], { env, stdio: ['ignore', 'ignore', 'ignore'] })
  const stops: (() => void)[] = []
  const stop = () => stops.reverse().forEach((s) => s())
  try {
    docker('run', '-d', '--rm', '--name', `${id}-db`, '-e', 'POSTGRES_USER=atlas', '-e',
      `POSTGRES_PASSWORD=${password}`, '-p', `127.0.0.1:${db}:5432`, 'postgres:17-alpine')
    stops.push(() => docker('stop', `${id}-db`))
    docker('run', '-d', '--rm', '--name', `${id}-login`, '-e', 'JSON_CONFIG={"interactiveLogin":true}', '-p',
      `127.0.0.1:${login}:8080`, 'ghcr.io/navikt/mock-oauth2-server:8.1.1')
    stops.push(() => docker('stop', `${id}-login`))
    await until(() => atlas('migrate'))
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

    const server = spawn(JAVA, ['-jar', JAR, 'serve'], { env, stdio: ['ignore', 'ignore', 'inherit'] })
    stops.push(() => server.kill())
    process.env.ATLAS_URL = `http://localhost:${web}`
    await until(() => ok(`${process.env.ATLAS_URL}/`))
  } catch (e) {
    stop()
    throw e
  }
  return stop
}

function freePort(): Promise<number> {
  return new Promise((resolve) => {
    const probe = createServer().listen(0, '127.0.0.1', () => {
      const { port } = probe.address() as AddressInfo
      probe.close(() => resolve(port))
    })
  })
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
