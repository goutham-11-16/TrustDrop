import { initializeApp, getApps } from 'firebase/app';
import { getAuth, GoogleAuthProvider, signInWithPopup } from 'firebase/auth';

export const FIREBASE_WEB_CONFIG = {
  apiKey: 'AIzaSyACItNyx1RdUEVp377uuQVfKRYYRVHhukw',
  authDomain: 'trustdrop-app-1116.firebaseapp.com',
  projectId: 'trustdrop-app-1116',
  storageBucket: 'trustdrop-app-1116.firebasestorage.app',
  messagingSenderId: '836533628567',
  appId: '1:836533628567:web:16963ca26559ca421ec3d2',
};

function ensureFirebaseAuth() {
  const app = getApps().length > 0 ? getApps()[0] : initializeApp(FIREBASE_WEB_CONFIG);
  return getAuth(app);
}

export async function signInWithGoogleWeb(): Promise<{ idToken: string; email: string | null; displayName: string | null }> {
  const auth = ensureFirebaseAuth();
  const provider = new GoogleAuthProvider();
  provider.setCustomParameters({ prompt: 'select_account' });
  const cred = await signInWithPopup(auth, provider);
  const idToken = await cred.user.getIdToken(true);
  return {
    idToken,
    email: cred.user.email,
    displayName: cred.user.displayName,
  };
}
