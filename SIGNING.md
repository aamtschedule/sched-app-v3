# Fixed signing key (one-time setup)

Without this, every GitHub build uses a new temporary key and Android says "package conflict".

1. On a PC with Java, create the key ONCE and back it up somewhere safe (if you lose it, updates break again):
   keytool -genkeypair -v -keystore aamt.jks -alias aamt -keyalg RSA -keysize 2048 -validity 10000
2. Turn it into text:  base64 -w0 aamt.jks   (Windows PowerShell: [Convert]::ToBase64String([IO.File]::ReadAllBytes("aamt.jks")))
3. GitHub repo > Settings > Secrets and variables > Actions > New repository secret. Add:
   KEYSTORE_B64      the long base64 text
   KEYSTORE_PASSWORD the keystore password you chose
   KEY_ALIAS         aamt
   KEY_PASSWORD      the key password (same as the keystore password if you pressed Enter)
4. Run the workflow. Do NOT commit aamt.jks to the repo.

The first APK signed with the new key still needs the old app uninstalled once. After that every update installs over it.
