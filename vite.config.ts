import basicSsl from '@vitejs/plugin-basic-ssl'
import { defineConfig } from 'vite'

// `npm run phone` serves over HTTPS on the LAN so the phone camera can scan live
// (browsers only allow getUserMedia on HTTPS or localhost).
export default defineConfig(({ mode }) => ({
  base: './', // relative paths: the build works from any sub-folder or static host
  plugins: mode === 'phone' ? [basicSsl()] : [],
  server: mode === 'phone' ? { host: true } : {},
}))
