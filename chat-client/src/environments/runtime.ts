import type { FirebaseOptions } from 'firebase/app';

declare global {
  interface Window { chatifyConfig?: { firebase?: FirebaseOptions; vapidKey?: string }; }
}
const config = globalThis.window?.chatifyConfig;
export const environment = {
  production: true,
  apiUrl: globalThis.location?.origin ?? '',
  firebase: config?.firebase,
  vapidKey: config?.vapidKey
};
