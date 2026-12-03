# Privacy Policy for Shoki

**Last updated:** December 3, 2026  
**Developer:** Piyush Prakash Jadhav  
**Contact:** piyushtoop@gmail.com

Shoki is a minimalist, offline-first Android home launcher. We respect your privacy and designed Shoki so your personal information stays on your device.

## 1. Offline-First Architecture
Shoki does **not** request `android.permission.INTERNET` and operates without developer servers, user accounts, analytics trackers, or third-party advertising SDKs.

## 2. Optional Device Permissions & Local Data
All optional permissions are used strictly on-device to power features you explicitly enable:
- **Calendar (`READ_CALENDAR`)**: Reads today's calendar events locally from Android's Calendar Provider to display them on your home screen. Data is never transmitted off your device.
- **Usage Access (`PACKAGE_USAGE_STATS`)**: Reads daily app usage durations locally to display your screen-time glance and enforce daily app limits you configure.
- **Display Over Other Apps (`SYSTEM_ALERT_WINDOW`) & Foreground Service (`FOREGROUND_SERVICE_SPECIAL_USE`)**: Used only when you configure daily app limits so Shoki can enforce time limits with a gentle pause screen and persistent timer notification.
- **Notification Access (`BIND_NOTIFICATION_LISTENER_SERVICE`)**: Optional integration to detect Duolingo streak notifications locally so your streak widget updates automatically. Other notifications are ignored and never stored or transmitted.
- **App Management (`REQUEST_DELETE_PACKAGES`)**: Used only when you choose "Uninstall" from the app drawer to open Android's system uninstall dialog.

## 3. Payments & Subscriptions (Shoki Pro)
Optional upgrades (**Shoki Pro**) are processed securely by **Google Play Billing**. Shoki does not collect, process, or store your credit card, UPI, or banking details. Google Play's Privacy Policy applies to purchase transactions.

## 4. Bug Reports & Support Emails
If you choose **Settings → Report a Bug**, Shoki prepares a draft inside your own email app addressed to `piyushtoop@gmail.com` with your description and optional non-personal device diagnostics (phone model, Android version, app version, theme). Nothing is sent unless you review and send the email yourself.

## 5. Children's Privacy
Shoki does not knowingly collect personal data from anyone, including children under 13.

## 6. Contact
For privacy questions or support, email **piyushtoop@gmail.com**.
