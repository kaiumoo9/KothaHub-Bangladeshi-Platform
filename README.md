# KothaHub Android App

## ফোনে সরাসরি ইনস্টল করার সবচেয়ে সহজ উপায় (Direct Phone Install)

### ১) গিটহাব থেকে সরাসরি `KothaHub.apk` ইনস্টল (কোনো বিল্ড ছাড়াই):
1. AI Studio থেকে **Push to GitHub** দিন।
2. আপনার GitHub রিপোজিটরির মূল ফোল্ডারেই **`KothaHub.apk`** ফাইলটি চলে আসবে।
3. ফোনের ব্রাউজার থেকে GitHub-এ গিয়ে **`KothaHub.apk` → View raw / Download** চাপুন এবং ডাউনলোড হলে ফাইলটিতে ট্যাপ করে **Install** দিন।

*(এছাড়া AI Studio-এর Settings মেনু থেকেও সরাসরি APK জেনারেট করে ডাউনলোড করা যায়।)*

### ২) গিটহাব অটো-বিল্ড (GitHub Actions / Releases):
- যেকোনো ব্রাঞ্চে পুশ করলে **Actions → Build KothaHub APK** স্বয়ংক্রিয়ভাবে নতুন APK তৈরি করে **Artifacts** এবং **Releases → Latest**-এ আপলোড করে দেয়।
- চাইলে **Actions → Build KothaHub APK → Run workflow** থেকে ম্যানুয়ালিও বিল্ড চালাতে পারবেন।
