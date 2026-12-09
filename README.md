# IPTV Player pour Formuler Z11 (Android TV)

Lecteur IPTV léger, piloté à la télécommande.

## Fonctions
Interface inspirée de Wave IPTV, pensée pour la télécommande :
- **Menu latéral** : TV en direct, Favoris, Récents, Recherche, Réglages
- **Aperçu intégré** : OK sur une chaîne la lance dans la fenêtre d'aperçu ; OK à nouveau passe en plein écran
- **Reprise** : la dernière chaîne regardée se relance en aperçu à l'ouverture
- Sources **Xtream Codes** ou **M3U**, catégories du fournisseur, logos
- Favoris par appui long sur OK, historique des 30 dernières chaînes, recherche sans accents
- Lecture ExoPlayer (TS et HLS), repli automatique en HLS si le flux TS échoue

### En plein écran
- Bas / CH+ : chaîne suivante · Haut / CH− : chaîne précédente
- Gauche : liste des chaînes par-dessus la vidéo
- OK / Info : bandeau de la chaîne
- Touches numériques : aller à une chaîne
- Retour : revenir à la navigation (la chaîne continue en aperçu)

## Compilation
Chaque push sur `main` compile l'APK via GitHub Actions et le publie dans **Releases**
(`formuler-iptv.apk`). La clé de signature est fixe (`keystore/`), donc les mises à jour
s'installent par-dessus la version précédente.

## Installation sur la Formuler
1. Télécharger `formuler-iptv.apk` depuis la page Releases.
2. Le copier sur une clé USB, puis l'ouvrir depuis le gestionnaire de fichiers de la box
   (autoriser l'installation d'applications inconnues si demandé).
3. L'application apparaît dans la liste des applications sous le nom **IPTV Player**.
