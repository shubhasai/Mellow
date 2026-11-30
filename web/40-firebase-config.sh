#!/bin/sh
# Runs when the container starts (the nginx image runs everything in /docker-entrypoint.d).
# firebase-config.js is not in the repository, so it is written here from the container's
# environment. Set the variables in Coolify; the names match the Firebase Console web app config.
set -eu

out=/usr/share/nginx/html/firebase-config.js

if [ -z "${FIREBASE_API_KEY:-}" ] || [ -z "${FIREBASE_APP_ID:-}" ]; then
  echo "firebase-config: FIREBASE_API_KEY and FIREBASE_APP_ID are not set." >&2
  echo "firebase-config: the page will load, but sign-in, sync and Milo will not work." >&2
  rm -f "$out"
  exit 0
fi

project="${FIREBASE_PROJECT_ID:-mellow-by-olyxit}"

cat > "$out" <<EOF
export const firebaseConfig = {
  apiKey: "${FIREBASE_API_KEY}",
  authDomain: "${FIREBASE_AUTH_DOMAIN:-$project.firebaseapp.com}",
  projectId: "$project",
  storageBucket: "${FIREBASE_STORAGE_BUCKET:-$project.firebasestorage.app}",
  messagingSenderId: "${FIREBASE_MESSAGING_SENDER_ID:-}",
  appId: "${FIREBASE_APP_ID}"
};

export const appCheckSiteKey = "${APPCHECK_SITE_KEY:-REPLACE_WITH_RECAPTCHA_ENTERPRISE_SITE_KEY}";
EOF

echo "firebase-config: wrote $out for project $project"
