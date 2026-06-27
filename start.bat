@echo off
title ReconStudio - Quest 3 -^> PC reconstruction
cd /d "%~dp0tools\reconstudio"

echo ============================================================
echo  ReconStudio
echo  Otvara se kartica u browseru: http://localhost:8501
echo  (zatvori ovaj prozor da zaustavis aplikaciju)
echo ============================================================
echo.

python -m streamlit run app.py
if errorlevel 1 (
  echo.
  echo [GRESKA] Nije uspelo pokretanje. Proveri da li je Python instaliran
  echo i da li postoji streamlit:  python -m pip install streamlit pycolmap
)
pause
