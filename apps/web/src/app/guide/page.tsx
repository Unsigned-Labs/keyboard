import Link from "next/link";

const styles = [
  { id: "phonetic", title: "Phonetic", platform: "Web, Extension, Linux, and Android" },
  { id: "native", title: "Letters", platform: "Android" },
  { id: "latin", title: "English letters", platform: "Web, Extension, Linux, and Android" },
] as const;

const languages = [
  {
    id: "assamese", name: "Assamese", tag: "as", nativeName: "অসমীয়া",
    phonetic: <>
      Type <code>bhaxa</code> for <span lang="as" className="native-text">ভাষা</span>. Use <code>x</code> for{" "}
      <span lang="as" className="native-text">স</span>. Use a dot to type a separate vowel after a consonant:{" "}
      <code>mo.i</code> gives <span lang="as" className="native-text">মই</span>.
    </>,
    native: <>
      Tap <span lang="as" className="native-text">ক</span> then <span lang="as" className="native-text">ই</span> to get{" "}
      <span lang="as" className="native-text">কি</span>: after the consonant, the vowel key adds its mark.
      Tap <kbd lang="as" className="native-text">১/২</kbd> for more letters and Assamese digits.
    </>,
    latinExample: "bhaxa",
  },
  {
    id: "bangla", name: "Bengali", tag: "bn", nativeName: "বাংলা",
    phonetic: <>
      Type <code>bangla</code> for <span lang="bn" className="native-text">বাংলা</span> or <code>ami</code> for{" "}
      <span lang="bn" className="native-text">আমি</span>.
    </>,
    native: <>
      Tap <span lang="bn" className="native-text">ক</span> then <span lang="bn" className="native-text">ই</span> to get{" "}
      <span lang="bn" className="native-text">কি</span>. To insert the full letter <span lang="bn" className="native-text">ই</span> after a consonant,
      hold the vowel key instead. Tap <kbd>#+=</kbd> for digits and extra marks.
    </>,
    latinExample: "bangla",
  },
  {
    id: "hindi", name: "Hindi", tag: "hi", nativeName: "हिन्दी",
    phonetic: <>
      Type <code>namaste</code> for <span lang="hi" className="native-text">नमस्ते</span> or <code>namaskar</code> for{" "}
      <span lang="hi" className="native-text">नमस्कार</span>.
    </>,
    native: <>
      Tap the Devanagari keys <span lang="hi" className="native-text">क</span> then <span lang="hi" className="native-text">इ</span> to get{" "}
      <span lang="hi" className="native-text">कि</span>. Hold the vowel key to insert the full letter{" "}
      <span lang="hi" className="native-text">इ</span> instead. Tap <kbd>#+=</kbd> for digits and extra marks.
    </>,
    latinExample: "namaste",
  },
];

export default function TypingGuide() {
  return (
    <article className="site-width site-page leading-relaxed">
      <h1 className="site-title">Typing Guide</h1>
      <p className="mt-4">
        Phonetic styles turn English letters into Indian scripts. Letters styles put
        the script directly on the keys. English letters styles keep English letters with Romanized suggestions and next-word prediction.
      </p>
      <p className="mt-3">
        Every app includes English and adds Indian languages from the signed pack registry: the browser demo and extension under
        <strong> Languages</strong>, the Linux engine (Fcitx5 and IBus) with <code>unsigned-keyboard registry install</code>, and the
        Android app during onboarding or in Settings. All of them type with optional autocorrect, next-word predictions and private
        on-device learning; Android adds swipe typing, offline voice input and offline translation.
      </p>

      <nav aria-labelledby="contents" className="my-7 border-y py-4 text-sm">
        <h2 id="contents" className="font-semibold">On this page</h2>
        <ul className="mt-1">
          {languages.map((language) => (
            <li key={language.id} className="flex flex-wrap items-baseline gap-x-4">
              <span className="w-[4.75rem] font-medium">{language.name}</span>
              <ul className="flex flex-wrap gap-x-3">
                {styles.map((style) => (
                  <li key={style.id}>
                    <a className="site-link inline-flex min-h-8 items-center" href={`#${language.id}-${style.id}`}
                      aria-label={`${language.name} ${style.title}`}>{style.title}</a>
                  </li>
                ))}
              </ul>
            </li>
          ))}
          <li><a className="site-link inline-flex min-h-8 items-center" href="#english">English</a></li>
        </ul>
      </nav>

      <section>
        <h2 className="site-heading">Switch typing styles</h2>
        <p className="mt-2">
          In the browser demo, add languages under <strong>Languages</strong>, then choose a style from the <strong>Language</strong> menu.
          On Android, install Indian language
          packs during onboarding or in <strong>Settings → Packs</strong>, then tap the globe key
          (it shows the current style’s label) to cycle through enabled styles, or hold it to pick one.
          Choose which styles appear in <strong>Settings → Languages</strong>.
        </p>
        <p className="mt-2 flex flex-wrap gap-x-5">
          <Link href="/try" prefetch={false} className="site-link inline-flex min-h-8 items-center">Try in browser</Link>
          <Link href="/studio" prefetch={false} className="site-link inline-flex min-h-8 items-center">Pack Studio</Link>
          <Link href="/download/android" prefetch={false} className="site-link inline-flex min-h-8 items-center">Android setup instructions</Link>
        </p>
        <p className="mt-4 text-sm text-muted-foreground">
          The examples below show phonetic, native and Romanized Latin typing in Assamese, Bengali and Hindi once they are added, and English; every Indian language follows the same styles.
        </p>
      </section>

      {languages.map((language) => (
        <section key={language.id} className="mt-8 border-t pt-5">
          <h2 className="site-heading">
            {language.name}{" "}
            <span lang={language.tag} className="native-text font-normal text-muted-foreground">{language.nativeName}</span>
          </h2>
          {styles.map((style) => (
            <div key={style.id} className="mt-4">
              <h3 id={`${language.id}-${style.id}`} className="scroll-mt-4 font-semibold">
                {style.title}{" "}<span className="text-sm font-normal text-muted-foreground">· {style.platform}</span>
              </h3>
              <p className="mt-1">
                {style.id === "latin" ? <>
                  Use QWERTY to write {language.name} in Latin letters. <code>{language.latinExample}</code> stays <code>{language.latinExample}</code>,
                  with Romanized completions and next-word predictions from the language’s Latin dictionary.
                </> : language[style.id]}
              </p>
            </div>
          ))}
        </section>
      ))}

      <section className="mt-8 border-t pt-5">
        <h2 id="english" className="site-heading scroll-mt-4">English <span className="text-sm font-normal text-muted-foreground">· All platforms</span></h2>
        <p className="mt-2">
          Type on QWERTY. When word suggestions are on, the keyboard offers completions and spellings above the keys.
          Tap a suggestion to use it. If autocorrect is off, typing <code>helo</code> and pressing Space keeps <code>helo</code>:
          suggestions aren’t autocorrect unless you enable autocorrect on Space.
        </p>
      </section>
    </article>
  );
}
