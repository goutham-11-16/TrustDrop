import { initializeApp, getApps } from 'firebase/app';
import {
  getAuth,
  getRedirectResult,
  GoogleAuthProvider,
  signInWithPopup,
  signInWithRedirect,
} from 'firebase/auth';

export const FIREBASE_WEB_CONFIG = {
  apiKey: 'AIzaSyACItNyx1RdUEVp377uuQVfKRYYRVHhukw',
  authDomain: 'trustdrop-app-1116.firebaseapp.com',
  projectId: 'trustdrop-app-1116',
  storageBucket: 'trustdrop-app-1116.firebasestorage.app',
  messagingSenderId: '836533628567',
  appId: '1:836533628567:web:16963ca26559ca421ec3d2',
};

const GOOGLE_REDIRECT_INTENT_KEY = 'trustdrop_google_redirect_intent_v1';

export interface GoogleAuthWebResult {
  idToken: string;
  email: string | null;
  displayName: string | null;
}

function ensureFirebaseAuth() {
  const app = getApps().length > 0 ? getApps()[0] : initializeApp(FIREBASE_WEB_CONFIG);
  return getAuth(app);
}

function isLocalOrPrivateHost(hostname: string): boolean {
  const h = hostname.toLowerCase();
  if (h === '127.0.0.1' || h === '::1' || h === '[::1]' || h === '0.0.0.0' || h === 'localhost') {
    return true;
  }
  return /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(h);
}

function isFirstPartyFirebaseHost(hostname: string): boolean {
  const h = hostname.toLowerCase();
  return h.endsWith('.firebaseapp.com') || h.endsWith('.web.app');
}

export function formatFirebaseAuthError(err: unknown): Error {
  const code = typeof (err as { code?: unknown })?.code === 'string' ? (err as { code: string }).code : '';
  const rawMsg = err instanceof Error ? err.message : String(err || 'Google Sign-In failed');
  const hostname = typeof window !== 'undefined' ? window.location.hostname : '';
  const port = typeof window !== 'undefined' ? window.location.port : '';
  const origin = typeof window !== 'undefined' ? window.location.origin : '';

  let message = rawMsg;
  if (code === 'auth/unauthorized-domain') {
    if (isLocalOrPrivateHost(hostname)) {
      const localSuggestion = `http://localhost:${port || '5173'}`;
      message =
        `Google Sign-In is blocked because "${hostname}" is not in Firebase Authorized domains. ` +
        `Open ${localSuggestion} or https://trustdrop-app-1116.web.app, or add "${hostname}" in Firebase Console → Authentication → Settings → Authorized domains.`;
    } else {
      message =
        `Google Sign-In is blocked on "${hostname || 'this domain'}". ` +
        `Open https://trustdrop-web.vercel.app or https://trustdrop-app-1116.web.app, or add "${hostname}" in Firebase Console → Authentication → Settings → Authorized domains.`;
    }
  } else if (code === 'auth/popup-blocked') {
    message = `Google Sign-In pop-up was blocked by your browser. Allow pop-ups for ${origin || 'this site'} and try again.`;
  } else if (code === 'auth/popup-closed-by-user' || code === 'auth/cancelled-popup-request') {
    message = 'Google Sign-In was cancelled before completion.';
  } else if (code === 'auth/network-request-failed') {
    message = 'Network error connecting to Google Sign-In. Check your internet connection or proxy settings.';
  } else if (code === 'auth/operation-not-allowed') {
    message = `Google Sign-In is not enabled for Firebase project ${FIREBASE_WEB_CONFIG.projectId}.`;
  }

  const out = new Error(message) as Error & { code?: string };
  if (code) out.code = code;
  return out;
}

export async function signInWithGoogleWeb(intent: 'signin' | 'link' = 'signin'): Promise<GoogleAuthWebResult> {
  const auth = ensureFirebaseAuth();
  const provider = new GoogleAuthProvider();
  provider.setCustomParameters({ prompt: 'select_account' });
  try {
    const cred = await signInWithPopup(auth, provider);
    const idToken = await cred.user.getIdToken(true);
    return {
      idToken,
      email: cred.user.email,
      displayName: cred.user.displayName,
    };
  } catch (err) {
    const code = typeof (err as { code?: unknown })?.code === 'string' ? (err as { code: string }).code : '';
    const hostname = typeof window !== 'undefined' ? window.location.hostname : '';
    // Full-page redirect requires first-party hosting storage unless the origin proxies /__/auth/handler
    if (code === 'auth/popup-blocked' && isFirstPartyFirebaseHost(hostname)) {
      sessionStorage.setItem(GOOGLE_REDIRECT_INTENT_KEY, intent);
      await signInWithRedirect(auth, provider);
      return new Promise<GoogleAuthWebResult>(() => {
        // Browser navigates away immediately for redirect flow
      });
    }
    throw formatFirebaseAuthError(err);
  }
}

export async function consumeGoogleRedirectResult(): Promise<{
  intent: 'signin' | 'link';
  result: GoogleAuthWebResult;
} | null> {
  const rawIntent = sessionStorage.getItem(GOOGLE_REDIRECT_INTENT_KEY);
  sessionStorage.removeItem(GOOGLE_REDIRECT_INTENT_KEY);
  try {
    const auth = ensureFirebaseAuth();
    const cred = await getRedirectResult(auth);
    if (!cred?.user) return null;
    const idToken = await cred.user.getIdToken(true);
    return {
      intent: rawIntent === 'link' ? 'link' : 'signin',
      result: {
        idToken,
        email: cred.user.email,
        displayName: cred.user.displayName,
      },
    };
  } catch (err) {
    throw formatFirebaseAuthError(err);
  }
}
