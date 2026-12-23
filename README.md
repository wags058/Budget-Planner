# Budget Planner

A personal budgeting app for Windows/Linux (Python and PySide6) and Android (Java). Organize bills and income into categories, calculate account totals, exclude irregular items from totals, customize colors and fonts, and sync a shared JSON budget through Google Drive.

## Desktop

Install Python and the dependencies, then run:

```sh
python -m pip install -r requirements.txt
python budget_planner.py
```

The app starts with empty categories and saves to a local `budget-data.json` file. For Drive sync, keep the app and its budget file in a Google Drive desktop folder.

## Android

The source and build instructions are in [mobile-budget](mobile-budget/README.md). Copy `budget-data.example.json` into your own Google Drive as `budget-data.json` and connect the app to it using the Android file picker. Both platforms can use the same file.

The repository contains only empty example data. Keep your real budget and signing keys outside version control.
