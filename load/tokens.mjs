// Test identities for the load test (story 6.4): USERS access tokens signed by a key that lives only in this process.
// Writes .out/jwks/jwks.json (public key, served to the API) and .out/tokens.json (bearer tokens; gitignored).
import { generateKeyPairSync, createSign } from 'node:crypto'
import { mkdirSync, writeFileSync } from 'node:fs'

const users = Number(process.argv[2] ?? 2000)
const out = new URL('./.out/', import.meta.url)
mkdirSync(new URL('jwks/', out), { recursive: true })

const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 })
const kid = 'hdra-load'
const jwk = { ...publicKey.export({ format: 'jwk' }), kid, alg: 'RS256', use: 'sig' }
writeFileSync(new URL('jwks/jwks.json', out), JSON.stringify({ keys: [jwk] }))

const b64 = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')
const header = b64({ alg: 'RS256', typ: 'JWT', kid })
const iat = Math.floor(Date.now() / 1000)
const tokens = Array.from({ length: users }, (_, i) => {
  const sub = `load-${String(i).padStart(5, '0')}`
  const claims = b64({ iss: 'http://hdra-load', aud: 'hdra-api', sub, name: `Load ${i}`, iat, exp: iat + 3600 })
  const signature = createSign('RSA-SHA256').update(`${header}.${claims}`).sign(privateKey).toString('base64url')
  return `${header}.${claims}.${signature}`
})
writeFileSync(new URL('tokens.json', out), JSON.stringify(tokens))
console.log(`${users} tokens, valid 1 h`)
