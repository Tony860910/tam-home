# TaM - Home

Appli Android perso. Elle indique **quand partir et quel tram ou bus prendre** pour rentrer chez toi, ou pour aller à une adresse avant une heure donnée. Elle s'appuie sur le temps réel officiel de la TaM.

- **Rentrer** : la position est suivie et la notification se met à jour en continu (« Pars dans 3 min · Tram 1 vers Mosson à Comédie à 11:07, temps réel »). Le téléphone vibre à 3 min, puis au moment de partir, et aussi si le tram prend du retard.
- **Aller à…** (proposé quand tu es à la maison) : tu saisis une adresse et, si tu veux, une heure d'arrivée. Si le départ est loin, une alarme réveille l'appli 30 min avant pour affiner avec le temps réel.

## Télécharger l'appli
**[⬇️ TaM-Home-debug.apk (dernière version)](https://github.com/Tony860910/tam-home/releases/latest/download/TaM-Home-debug.apk)**

Ouvre ce lien sur le téléphone Android, puis ouvre le fichier téléchargé et autorise l'installation si Android le demande. L'APK est recompilé automatiquement à chaque changement sur `main`.

## Données
| Source | URL |
|---|---|
| Réseau théorique (GTFS) — horaires et noms d'arrêts | `https://gtfsproxy.e-tam.fr/COMMON/GTFS.zip` (mis à jour chaque semaine sur Wi-Fi) |
| Temps réel (GTFS-RT, Protobuf) | `https://gtfsproxy.e-tam.fr/COMMON/TripUpdate.pb` (toutes les 30 s pendant un trajet) |
| Adresses | `https://api-adresse.data.gouv.fr/search/` (seul le texte saisi est envoyé) |
| Lieux (hôtels, monuments…) | `https://nominatim.openstreetmap.org/search` (OpenStreetMap, repli si BAN et GTFS ne renvoient rien) |

Données TaM / Montpellier Méditerranée Métropole, licence ODbL.

## Installation des outils (une fois)
```bash
brew install --cask temurin@17
brew install --cask android-commandlinetools
brew install gradle
```
```bash
yes | sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"
```
```bash
echo "sdk.dir=$(brew --prefix)/share/android-commandlinetools" > local.properties
```
```bash
gradle wrapper --gradle-version 8.11.1
```
Si tu préfères un IDE, installe Android Studio et ouvre le dossier : il s'occupe de tout ça.

## Tests
```bash
curl -o data/GTFS.zip https://gtfsproxy.e-tam.fr/COMMON/GTFS.zip
```
```bash
./gradlew test
```
- `RoutingTest` vérifie le calcul sur un mini-réseau : correspondance, « arriver avant », retard temps réel et course supprimée.
- `RealNetworkTest` porte sur le vrai réseau TaM (Mosson → Comédie) et le flux temps réel en direct.
- `StopSearchTest` vérifie la recherche par nom d'arrêt (« Mosson », préfixes « Gare », accents, doublons) et le tri par proximité.

## Compiler et installer
```bash
./gradlew assembleDebug
```
Sur le téléphone, active le débogage USB (Options pour les développeurs) et branche-le, puis :
```bash
adb install -r app/build/outputs/apk/debug/TaM-Home-debug.apk
```
Au premier lancement : autorise la localisation et les notifications, puis va dans Réglages → tape ton adresse ou ton lieu → choisis le bon résultat.

## Structure
- `data/gtfs/` : import du GTFS, index binaire compact, mise à jour hebdomadaire.
- `data/realtime/` : lecture du Protobuf GTFS-RT.
- `routing/` : horaires du jour avec le temps réel appliqué, algorithme RAPTOR, planificateur (« partir à » et « arriver avant »), textes affichés.
- `session/` : service au premier plan, notifications, alarme de départ.
- `ui/` : écrans Compose (accueil, aller à, réglages).

## Limites connues
- La marche est estimée à vol d'oiseau × 1,3 à 4,8 km/h (vitesse réglable), sans tracé réel des rues.
- Si une course n'est pas dans le flux temps réel, l'appli utilise l'horaire théorique et l'indique. Hors ligne (ou proxy injoignable), les dernières données temps réel récupérées sont conservées en fallback tant qu'elles couvrent le futur (~1 h) ; une ligne d'état permanente sur l'accueil affiche « Dernière actualisation : … » (blanc connecté, jaune warning précédé de « Hors ligne » coupé) ; le temps réel reprend automatiquement au retour du réseau.
