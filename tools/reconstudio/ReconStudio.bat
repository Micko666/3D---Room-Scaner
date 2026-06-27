@echo off
title ReconStudio
echo Starting ReconStudio... a browser tab will open at http://localhost:8501
python -m streamlit run "%~dp0app.py"
pause
