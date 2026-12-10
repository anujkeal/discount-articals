# BF Discount Scanner

Offline Android barcode scanner for Black Friday discounts. Kotlin, Jetpack Compose, CameraX and bundled Google ML Kit barcode scanning.

## Build
Open in Android Studio or run `gradle assembleDebug`. The APK is at `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions builds on every push to `main` and uploads the APK as `bf-discount-scanner-debug`.

## Update discount data
Replace `app/src/main/assets/discounts.json` with the current export, then rebuild. To extract it directly from the original HTML:

```bash
python tools/extract_data.py "BF Discount Scanner.html"
gradle assembleDebug
```

The JSON format matches the HTML `const D` object (`codes` and `rows`). The app loads it at startup and uses hash maps and sorted prefix indexes for lookup.

## Import and manage spreadsheets

From the camera screen, open **Manage data** and choose an `.xlsx` or `.csv` file. The importer looks for common EAN/barcode/GTIN, article/SKU, product name, price/MRP, and discount/offer headers, even when the header row is below a title row. It keeps every non-empty source column with each product so additional fields remain available in product details.

Imported catalogs are stored in the app's private device storage, included in search after each restart, and listed on the Manage data screen. Each catalog remains there until you delete it from that screen. Newer imported rows take precedence over built-in data when an EAN or article matches. Save legacy `.xls` files as `.xlsx` or `.csv` before importing.

Camera permission is required only for scanning; manual prefix search works without it.
