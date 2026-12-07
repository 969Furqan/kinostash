//! Language codes: ISO 639-1 ("en"), 639-2/T ("eng", "deu") and 639-2/B ("ger"), with English names.
//! Settings use 2-letter codes; subtitle addons mostly 3-letter ones (OpenSubtitles uses /B codes).

use std::sync::OnceLock;

// 639-1:639-2/T:639-2/B (when different):English name
const TABLE: &str = "aa:aar::Afar|ab:abk::Abkhazian|af:afr::Afrikaans|ak:aka::Akan|am:amh::Amharic|ar:ara::Arabic|an:arg::Aragonese|as:asm::Assamese|av:ava::Avaric|ae:ave::Avestan|ay:aym::Aymara|az:aze::Azerbaijani|ba:bak::Bashkir|bm:bam::Bambara|be:bel::Belarusian|bn:ben::Bangla|bi:bis::Bislama|bo:bod:tib:Tibetan|bs:bos::Bosnian|br:bre::Breton|bg:bul::Bulgarian|ca:cat::Catalan|cs:ces:cze:Czech|ch:cha::Chamorro|ce:che::Chechen|cu:chu::Church Slavic|cv:chv::Chuvash|kw:cor::Cornish|co:cos::Corsican|cr:cre::Cree|cy:cym:wel:Welsh|da:dan::Danish|de:deu:ger:German|dv:div::Divehi|dz:dzo::Dzongkha|el:ell:gre:Greek|en:eng::English|eo:epo::Esperanto|et:est::Estonian|eu:eus:baq:Basque|ee:ewe::Ewe|fo:fao::Faroese|fa:fas:per:Persian|fj:fij::Fijian|fi:fin::Finnish|fr:fra:fre:French|fy:fry::Western Frisian|ff:ful::Fula|gd:gla::Scottish Gaelic|ga:gle::Irish|gl:glg::Galician|gv:glv::Manx|gn:grn::Guarani|gu:guj::Gujarati|ht:hat::Haitian Creole|ha:hau::Hausa|he:heb::Hebrew|hz:her::Herero|hi:hin::Hindi|ho:hmo::Hiri Motu|hr:hrv::Croatian|hu:hun::Hungarian|hy:hye:arm:Armenian|ig:ibo::Igbo|io:ido::Ido|ii:iii::Sichuan Yi|iu:iku::Inuktitut|ie:ile::Interlingue|ia:ina::Interlingua|id:ind::Indonesian|ik:ipk::Inupiaq|is:isl:ice:Icelandic|it:ita::Italian|jv:jav::Javanese|ja:jpn::Japanese|kl:kal::Kalaallisut|kn:kan::Kannada|ks:kas::Kashmiri|ka:kat:geo:Georgian|kr:kau::Kanuri|kk:kaz::Kazakh|km:khm::Khmer|ki:kik::Kikuyu|rw:kin::Kinyarwanda|ky:kir::Kyrgyz|kv:kom::Komi|kg:kon::Kongo|ko:kor::Korean|kj:kua::Kuanyama|ku:kur::Kurdish|lo:lao::Lao|la:lat::Latin|lv:lav::Latvian|li:lim::Limburgish|ln:lin::Lingala|lt:lit::Lithuanian|lb:ltz::Luxembourgish|lu:lub::Luba-Katanga|lg:lug::Ganda|mh:mah::Marshallese|ml:mal::Malayalam|mr:mar::Marathi|mk:mkd:mac:Macedonian|mg:mlg::Malagasy|mt:mlt::Maltese|mn:mon::Mongolian|mi:mri:mao:Maori|ms:msa:may:Malay|my:mya:bur:Burmese|na:nau::Nauru|nv:nav::Navajo|nr:nbl::South Ndebele|nd:nde::North Ndebele|ng:ndo::Ndonga|ne:nep::Nepali|nl:nld:dut:Dutch|nn:nno::Norwegian Nynorsk|nb:nob::Norwegian Bokmål|no:nor::Norwegian|ny:nya::Nyanja|oc:oci::Occitan|oj:oji::Ojibwa|or:ori::Odia|om:orm::Oromo|os:oss::Ossetic|pa:pan::Punjabi|pi:pli::Pali|pl:pol::Polish|pt:por::Portuguese|ps:pus::Pashto|qu:que::Quechua|rm:roh::Romansh|ro:ron:rum:Romanian|rn:run::Rundi|ru:rus::Russian|sg:sag::Sango|sa:san::Sanskrit|si:sin::Sinhala|sk:slk:slo:Slovak|sl:slv::Slovenian|se:sme::Northern Sami|sm:smo::Samoan|sn:sna::Shona|sd:snd::Sindhi|so:som::Somali|st:sot::Southern Sotho|es:spa::Spanish|sq:sqi:alb:Albanian|sc:srd::Sardinian|sr:srp::Serbian|ss:ssw::Swati|su:sun::Sundanese|sw:swa::Swahili|sv:swe::Swedish|ty:tah::Tahitian|ta:tam::Tamil|tt:tat::Tatar|te:tel::Telugu|tg:tgk::Tajik|tl:tgl::Tagalog|th:tha::Thai|ti:tir::Tigrinya|to:ton::Tongan|tn:tsn::Tswana|ts:tso::Tsonga|tk:tuk::Turkmen|tr:tur::Turkish|tw:twi::Twi|ug:uig::Uyghur|uk:ukr::Ukrainian|ur:urd::Urdu|uz:uzb::Uzbek|ve:ven::Venda|vi:vie::Vietnamese|vo:vol::Volapük|wa:wln::Walloon|wo:wol::Wolof|xh:xho::Xhosa|yi:yid::Yiddish|yo:yor::Yoruba|za:zha::Zhuang|zh:zho:chi:Chinese|zu:zul::Zulu";

struct Lang {
    two: &'static str,
    t: &'static str,
    b: &'static str,
    name: &'static str,
}

fn table() -> &'static [Lang] {
    static T: OnceLock<Vec<Lang>> = OnceLock::new();
    T.get_or_init(|| {
        TABLE
            .split('|')
            .map(|e| {
                let p: Vec<&'static str> = e.splitn(4, ':').collect();
                Lang {
                    two: p[0],
                    t: p[1],
                    b: if p[2].is_empty() { p[1] } else { p[2] },
                    name: p[3],
                }
            })
            .collect()
    })
}

fn find(code: &str) -> Option<&'static Lang> {
    let c = code.trim().to_lowercase();
    // "pt-BR", "en_US": the language part.
    let c = c.split(['-', '_']).next().unwrap_or("");
    table().iter().find(|l| l.two == c || l.t == c || l.b == c)
}

/// The ISO 639-2/T code of any known code ("en" -> "eng", "ger" -> "deu"), else the code lowercased.
pub fn iso3(code: &str) -> String {
    find(code)
        .map(|l| l.t.to_string())
        .unwrap_or_else(|| code.trim().to_lowercase())
}

/// "en" == "eng" == "EN" == "ger"/"deu"/"de".
pub fn same_language(a: &str, b: &str) -> bool {
    if a.trim().is_empty() || b.trim().is_empty() {
        return false;
    }
    a.eq_ignore_ascii_case(b) || iso3(a) == iso3(b)
}

/// "eng"/"en" -> "English" (unknown codes are shown as they are).
pub fn display_name(code: &str) -> String {
    find(code)
        .map(|l| l.name.to_string())
        .unwrap_or_else(|| code.to_string())
}

/// Every language with a 2-letter code, as (code, name) sorted by name (for settings).
pub fn all() -> Vec<(&'static str, &'static str)> {
    let mut v: Vec<_> = table().iter().map(|l| (l.two, l.name)).collect();
    v.sort_by_key(|(_, n)| *n);
    v
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codes() {
        assert!(same_language("en", "eng"));
        assert!(same_language("EN", "eng"));
        assert!(same_language("de", "ger"));
        assert!(same_language("pt-BR", "por"));
        assert!(!same_language("en", "spa"));
        assert!(!same_language("", ""));
        assert_eq!(display_name("fre"), "French");
        assert_eq!(display_name("xyz"), "xyz");
        assert_eq!(iso3("zh"), "zho");
        assert_eq!(table().len(), 183);
    }
}
