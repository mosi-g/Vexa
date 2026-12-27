package dev.cluvex.zedsecure.domain.config

import kotlinx.serialization.Serializable

/**
 * Residential VPN (residentialvpn.io, Shifter network) profile:
 * one exit country. There is no account, credential or share link;
 * the connection is made by the Residential SDK, which exposes a
 * local SOCKS5 forwarder used as an engine front (like Geph/Lantern).
 *
 * The service is free because the user shares bandwidth: with
 * explicit consent (stored in ConfigRepository, default off, and
 * withdrawable in the account sheet) the phone becomes an exit node
 * for other people's traffic while idle / charging, Wi-Fi preferred.
 * Consent is never stored in the profile.
 */
@Serializable
data class ResidentialProfile(
    /** ISO country code of the residential exit, e.g. "us". */
    val countryCode: String = "",
    /** Display name at install time, e.g. "United States". */
    val countryName: String = "",
) {
    val isValid: Boolean get() = countryCode.length == 2
    val label: String get() = countryName.ifBlank { countryCode.uppercase() }
}

/**
 * The 120 exit countries offered by Residential VPN.
 * Source: shifter-io/web-proxy (SHIFTER_POOL_COUNTRIES +
 * GLOBAL_POOL_COUNTRIES), cross-checked against the official app's
 * bundled countries.json (same code set).
 */
val RESIDENTIAL_COUNTRIES: List<Pair<String, String>> = listOf(
    "us" to "United States",
    "gb" to "United Kingdom",
    "ca" to "Canada",
    "de" to "Germany",
    "it" to "Italy",
    "fr" to "France",
    "nl" to "Netherlands",
    "es" to "Spain",
    "pt" to "Portugal",
    "ie" to "Ireland",
    "at" to "Austria",
    "be" to "Belgium",
    "se" to "Sweden",
    "no" to "Norway",
    "fi" to "Finland",
    "au" to "Australia",
    "nz" to "New Zealand",
    "jp" to "Japan",
    "kr" to "South Korea",
    "sg" to "Singapore",
    "pl" to "Poland",
    "cz" to "Czech Republic",
    "gr" to "Greece",
    "hu" to "Hungary",
    "ro" to "Romania",
    "hr" to "Croatia",
    "si" to "Slovenia",
    "bg" to "Bulgaria",
    "rs" to "Serbia",
    "ua" to "Ukraine",
    "ru" to "Russia",
    "tr" to "Turkey",
    "ae" to "United Arab Emirates",
    "sa" to "Saudi Arabia",
    "il" to "Israel",
    "tw" to "Taiwan",
    "br" to "Brazil",
    "mx" to "Mexico",
    "ar" to "Argentina",
    "cl" to "Chile",
    "co" to "Colombia",
    "pe" to "Peru",
    "za" to "South Africa",
    "my" to "Malaysia",
    "th" to "Thailand",
    "cn" to "China",
    "kz" to "Kazakhstan",
    "al" to "Albania",
    "dz" to "Algeria",
    "ao" to "Angola",
    "am" to "Armenia",
    "az" to "Azerbaijan",
    "bs" to "Bahamas",
    "bh" to "Bahrain",
    "bd" to "Bangladesh",
    "bb" to "Barbados",
    "by" to "Belarus",
    "bz" to "Belize",
    "bo" to "Bolivia",
    "ba" to "Bosnia and Herzegovina",
    "kh" to "Cambodia",
    "ky" to "Cayman Islands",
    "cr" to "Costa Rica",
    "do" to "Dominican Republic",
    "ec" to "Ecuador",
    "eg" to "Egypt",
    "sv" to "El Salvador",
    "ee" to "Estonia",
    "et" to "Ethiopia",
    "ga" to "Gabon",
    "ge" to "Georgia",
    "gh" to "Ghana",
    "gd" to "Grenada",
    "gt" to "Guatemala",
    "gy" to "Guyana",
    "hn" to "Honduras",
    "hk" to "Hong Kong",
    "in" to "India",
    "id" to "Indonesia",
    "ir" to "Iran",
    "iq" to "Iraq",
    "jm" to "Jamaica",
    "jo" to "Jordan",
    "ke" to "Kenya",
    "kw" to "Kuwait",
    "kg" to "Kyrgyzstan",
    "lv" to "Latvia",
    "lb" to "Lebanon",
    "ly" to "Libya",
    "lt" to "Lithuania",
    "mo" to "Macao",
    "mv" to "Maldives",
    "mt" to "Malta",
    "md" to "Moldova",
    "mn" to "Mongolia",
    "ma" to "Morocco",
    "mz" to "Mozambique",
    "np" to "Nepal",
    "ni" to "Nicaragua",
    "ng" to "Nigeria",
    "mk" to "North Macedonia",
    "om" to "Oman",
    "pk" to "Pakistan",
    "ps" to "Palestine",
    "ph" to "Philippines",
    "pr" to "Puerto Rico",
    "qa" to "Qatar",
    "cg" to "Republic of the Congo",
    "kn" to "Saint Kitts and Nevis",
    "sk" to "Slovakia",
    "lk" to "Sri Lanka",
    "sy" to "Syria",
    "tt" to "Trinidad and Tobago",
    "tn" to "Tunisia",
    "vi" to "U.S. Virgin Islands",
    "uy" to "Uruguay",
    "uz" to "Uzbekistan",
    "ve" to "Venezuela",
    "vn" to "Vietnam",
    "zw" to "Zimbabwe",
)
