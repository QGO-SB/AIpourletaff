# 📦 Suivi Colis — appli Android

Appli Android qui **retrouve automatiquement vos colis commandés** et **vous notifie** à chaque étape :
expédition, en cours de livraison, disponible en point relais, livré.

## Installer l'APK

L'APK est compilé par GitHub Actions à chaque modification de `suivi-colis/` et publié dans les
**Releases** du dépôt. Depuis le téléphone :

1. Ouvrez la page des Releases du dépôt et téléchargez `SuiviColis.apk`
   (lien direct vers la dernière version : `https://github.com/QGO-SB/AIpourletaff/releases/latest/download/SuiviColis.apk`).
2. Ouvrez le fichier, autorisez « Installer des applis inconnues » pour votre navigateur.
3. Au premier lancement, acceptez les notifications.

## Comment les colis sont retrouvés

| Source | Fonctionnement |
| --- | --- |
| **E-mails** (Gmail ou tout serveur IMAP) | Analyse les e-mails d'expédition (Amazon, Vinted, Cdiscount, Zalando, AliExpress, transporteurs…) et en extrait les numéros de suivi ou les liens de suivi. |
| **Partage** | Dans n'importe quelle appli : *Partager* → *Suivi Colis* sur un e-mail, un SMS de transporteur ou une page. |
| **Manuel** | Bouton **+** pour saisir un numéro. |

Transporteurs reconnus : La Poste / Colissimo, Chronopost, UPS, DHL, FedEx/TNT, DPD, GLS, Mondial Relay,
Colis Privé, Relais Colis, Amazon Logistics, Cainiao/AliExpress, plus tous ceux couverts par 17TRACK.

> L'appli ne demande volontairement pas l'accès aux SMS : Google Play Protect bloque l'installation
> hors Play Store des applis qui le demandent (« Appli bloquée pour protéger votre appareil »).
> Pour un SMS de transporteur, utilisez *Partager → Suivi Colis*.

## Configuration (écran ⚙️ Réglages)

### Boîte mail Gmail
Google refuse le mot de passe habituel en IMAP. Il faut un **mot de passe d'application** :
1. Activez la validation en 2 étapes sur votre compte Google.
2. Allez sur <https://myaccount.google.com/apppasswords>, créez un mot de passe « Suivi Colis ».
3. Collez les 16 lettres dans l'appli, puis « Tester et analyser ».

Le mot de passe et les clés API sont chiffrés sur le téléphone (Android Keystore) et ne sont envoyés
qu'au serveur IMAP / aux API de suivi.

### Clés API de suivi (gratuites)
- **17TRACK** (tous transporteurs, détection automatique) : créez un compte sur <https://api.17track.net>,
  copiez la clé (« Security key ») dans l'appli. L'offre gratuite donne un quota limité de numéros par mois (chaque colis n'est inscrit qu'une fois).
- **La Poste** (Colissimo, Chronopost, Lettre suivie, sans quota serré) : créez un compte sur
  <https://developer.laposte.fr>, abonnez-vous à l'API « Suivi » et copiez la clé.

Sans clé, l'appli liste quand même vos colis et ouvre la page de suivi du transporteur, mais ne peut pas
détecter les changements de statut.

### Notifications
La vérification tourne en arrière-plan (15 min à 6 h, réglable). Pour des notifications fiables,
désactivez l'optimisation de batterie pour *Suivi Colis* si votre téléphone est agressif (Xiaomi, Huawei, Samsung…).

## Signature de l'APK

Pour pouvoir installer les nouvelles versions par-dessus l'ancienne, toutes les versions doivent être
signées avec la même clé. Par défaut, la CI génère une clé et la garde dans le cache GitHub Actions
(elle expire après 7 jours sans build). Pour une clé permanente, créez les secrets du dépôt
`KEYSTORE_BASE64` et `KEYSTORE_PASSWORD` (alias `suivicolis`) :

```bash
keytool -genkeypair -keystore suivicolis.jks -alias suivicolis -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 suivicolis.jks   # → valeur du secret KEYSTORE_BASE64
```

Si la signature change, désinstallez l'ancienne version avant d'installer la nouvelle.

## Développement

```bash
cd suivi-colis
./gradlew assembleRelease   # nécessite le SDK Android (compileSdk 35) et un JDK 17
```

Structure :
- `detect/TrackingExtractor.kt` — repérage des numéros de suivi (formats, libellés, liens)
- `sources/` — analyse des e-mails (IMAP)
- `tracking/Trackers.kt` — clients des API La Poste et 17TRACK
- `work/Sync.kt` — synchro périodique (WorkManager) et notifications
- `ui/` — interface Jetpack Compose
