import SwiftUI
import Combine

enum AppThemeMode: Int, CaseIterable, Identifiable {
    case system = 0
    case light = 1
    case dark = 2

    var id: Int { rawValue }

    var preferredColorScheme: ColorScheme? {
        switch self {
        case .system: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }

    func title(isEnglish: Bool) -> String {
        switch self {
        case .system: return isEnglish ? "System" : "Hệ thống"
        case .light: return isEnglish ? "Light" : "Sáng"
        case .dark: return isEnglish ? "Dark" : "Tối"
        }
    }
}

enum AppLanguage: String, CaseIterable, Identifiable {
    case vi = "vi"
    case en = "en"

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .vi: return "Tiếng Việt (Vi)"
        case .en: return "English (En)"
        }
    }
}

/// Persists Appearance (System / Light / Dark) and Language (Vi / En) across app launches.
@MainActor
final class AppSettings: ObservableObject {
    static let shared = AppSettings()

    private static let themeKey = "printerone_theme_mode"
    private static let langKey = "printerone_language"

    @Published var themeMode: AppThemeMode {
        didSet { UserDefaults.standard.set(themeMode.rawValue, forKey: Self.themeKey) }
    }

    @Published var language: AppLanguage {
        didSet { UserDefaults.standard.set(language.rawValue, forKey: Self.langKey) }
    }

    var isEnglish: Bool { language == .en }

    var preferredColorScheme: ColorScheme? { themeMode.preferredColorScheme }

    init() {
        let savedTheme = UserDefaults.standard.integer(forKey: Self.themeKey)
        self.themeMode = AppThemeMode(rawValue: savedTheme) ?? .system
        let savedLang = UserDefaults.standard.string(forKey: Self.langKey) ?? "vi"
        self.language = AppLanguage(rawValue: savedLang) ?? .vi
    }

    func t(_ vi: String, _ en: String) -> String {
        isEnglish ? en : vi
    }
}
