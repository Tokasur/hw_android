@echo off
setlocal enabledelayedexpansion
rem ---------------------------------------------------------------------------
rem Hedgewars — lancement pour les tests en reseau.
rem
rem Demande un pseudo a chaque lancement et garde un profil par pseudo, ce qui
rem permet de lancer le jeu autant de fois qu'on veut sur la meme machine :
rem chaque instance a ses propres reglages, et le serveur voit autant de
rem joueurs distincts. L'adresse du serveur est retenue d'une fois sur l'autre.
rem
rem A poser a cote de hedgewars.exe.
rem ---------------------------------------------------------------------------

cd /d "%~dp0"

if not exist "hedgewars.exe" (
    echo hedgewars.exe est introuvable : place ce fichier dans le dossier du jeu.
    pause
    exit /b 1
)

set "SERVERFILE=profiles\serveur.txt"
set "SERVER="
if exist "%SERVERFILE%" set /p SERVER=<"%SERVERFILE%"

echo.
echo   === Hedgewars — partie en reseau ===
echo.

set "NICK="
set /p NICK=  Pseudo (different pour chaque fenetre) :
if "!NICK!"=="" (
    echo   Il faut un pseudo.
    pause
    exit /b 1
)

if defined SERVER (
    set "NEWSERVER="
    set /p NEWSERVER=  Serveur [!SERVER!] :
    if not "!NEWSERVER!"=="" set "SERVER=!NEWSERVER!"
) else (
    set /p SERVER=  Serveur (adresse du PC qui heberge) :
)
if "!SERVER!"=="" (
    echo   Il faut une adresse de serveur.
    pause
    exit /b 1
)

rem Le port par defaut est 46631 ; on accepte "adresse" ou "adresse:port".
set "HOST=!SERVER!"
set "PORT=46631"
for /f "tokens=1,2 delims=:" %%a in ("!SERVER!") do (
    set "HOST=%%a"
    if not "%%b"=="" set "PORT=%%b"
)

rem Un dossier de profil par pseudo. Sans --config-dir, toutes les instances
rem partageraient les memes reglages et s'ecraseraient mutuellement.
set "PROFILE=profiles\!NICK!"
if not exist "!PROFILE!" mkdir "!PROFILE!" >nul 2>&1
if not exist "profiles" mkdir "profiles" >nul 2>&1
> "%SERVERFILE%" echo !SERVER!

rem Ecrit juste ce qu'il faut pour que la fenetre soit prete a jouer : le
rem pseudo, le serveur, et pas d'ecran de bienvenue.
> "!PROFILE!\settings.ini" (
    echo [net]
    echo nick=!NICK!
    echo ip=!HOST!
    echo port=!PORT!
    echo [frontend]
    echo firstLaunch=false
)

echo.
echo   !NICK! se connecte a !HOST!:!PORT!
echo   Dans le jeu : Reseau ^> Jouer en reseau local ^> Indiquer une adresse.
echo.

start "" "hedgewars.exe" "--config-dir=%~dp0!PROFILE!"
endlocal
