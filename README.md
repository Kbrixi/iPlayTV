# IPTV Player pour Formuler Z11 (Android TV)

Lecteur IPTV léger, piloté à la télécommande.

## Fonctions
- Sources : **Xtream Codes** (serveur + identifiant + mot de passe) ou **liste M3U** (URL)
- Catégories à gauche, chaînes à droite, avec logos
- Favoris : appui long sur OK sur une chaîne
- Lecture plein écran (ExoPlayer / Media3) : flux TS et HLS, avec repli automatique en HLS si le flux TS échoue
- Pendant la lecture :
  - Haut / CH+ : chaîne suivante ; Bas / CH− : chaîne précédente
  - OK / Info : bandeau de la chaîne
  - Touches numériques : aller directement à une chaîne
  - Retour : revenir à la liste

## Compilation
Chaque push sur `main` compile l'APK via GitHub Actions et le publie dans **Releases**
(`formuler-iptv.apk`). La clé de signature est fixe (`keystore/`), donc les mises à jour
s'installent par-dessus la version précédente.

## Installation sur la Formuler
1. Télécharger `formuler-iptv.apk` depuis la page Releases.
2. Le copier sur une clé USB, puis l'ouvrir depuis le gestionnaire de fichiers de la box
   (autoriser l'installation d'applications inconnues si demandé).
3. L'application apparaît dans la liste des applications sous le nom **IPTV Player**.
