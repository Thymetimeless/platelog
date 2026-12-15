// Ships the built app (dist/) and server/server.py to the PlateLog server over SSH, then restarts the service.
// The server address stays out of the repo: set PLATELOG_SSH=user@host (your server's SSH login) in your environment.
import { execFileSync } from 'node:child_process'

const target = process.env.PLATELOG_SSH
if (!target) {
  console.error('Set PLATELOG_SSH=user@host (the SSH login of your PlateLog server) and run again.')
  process.exit(1)
}
const run = (cmd, args) => execFileSync(cmd, args, { stdio: 'inherit' })

run('ssh', [target, 'rm -rf platelog/assets'])
run('scp', ['-r', 'dist/.', `${target}:platelog/`])
run('scp', ['server/server.py', `${target}:platelog-server/`])
run('ssh', [target, 'systemctl --user restart platelog'])
console.log(`Deployed to ${target.split('@').pop()}`)
