package com.example.phonon

/**
 * Wymowa angielskich zwrotów wplecionych w polski tekst.
 *
 * Niczego nie zgaduje: zamienia tylko słowa ze słownika i tylko wtedy, gdy stoją w ciągu,
 * który na pewno jest angielski (co najmniej dwa jednoznacznie angielskie słowa albo
 * trzy słowa ciągu z co najmniej jednym takim).
 */
internal object EnglishPhraseTranscriber {
    // Format: słowo=zapis fonetyczny. Nowe słowa można dopisywać tutaj.
    private val LEXICON: Map<String, String> = """
        i=aj you=ju he=hi she=szi it=yt we=łi they=dej me=mi him=him her=her us=as them=dem
        my=maj your=jor his=hyz our=ałer their=der its=yts this=dys that=dat these=diz those=dołz
        a=e an=en the=de and=end or=or but=bat if=yf so=soł because=bikoz of=ow to=tu in=yn on=on
        at=et for=for from=from with=łyf without=łyfałt about=ebałt into=yntu over=ołwer after=after
        before=bifor between=bitłin under=ander up=ap down=dałn out=ałt off=of
        am=em is=yz are=ar was=łoz were=łer be=bi been=bin being=biing have=hew has=hez had=hed
        do=du does=daz did=dyd done=dan will=łil would=łud can=ken could=kud should=szud may=mej
        might=majt must=mast
        not=not no=noł yes=jes don't=dołnt doesn't=dazent didn't=dydent can't=kant won't=łołnt
        isn't=yzent aren't=arent it's=yts i'm=ajm you're=jor we're=łir they're=der that's=dats
        let's=lets i'll=ajl i've=ajw what's=łots
        what=łot who=hu where=łer when=łen why=łaj how=hał which=łicz there=der here=hir
        all=ol any=eni some=sam more=mor most=mołst many=meni much=macz very=weri too=tu also=olsoł
        only=onli just=dżast now=nał then=den again=egen never=newer always=olłejz still=styl
        well=łel really=rili maybe=mejbi please=pliz thanks=fenks thank=fenk sorry=sori
        hello=heloł hi=haj bye=baj welcome=łelkam goodbye=gudbaj
        one=łan two=tu three=fri first=ferst last=last next=nekst new=nju old=ołld good=gud bad=bed
        best=best better=beter great=grejt big=byg small=smol long=long little=lytl right=rajt
        wrong=rong same=sejm other=ader own=ołn free=fri full=ful hard=hard easy=izi happy=hepi
        nice=najs beautiful=bjutiful real=ril true=tru sure=szur ready=redi open=ołpen
        time=tajm day=dej week=łik year=jir today=tudej tomorrow=tumoroł tonight=tunajt
        morning=morning night=najt evening=iwning birthday=byrfdej christmas=krysmes
        man=men woman=łumen people=pipl friend=frend friends=frendz family=femili child=czajld
        baby=bejbi guy=gaj girl=gerl boy=boj boss=bos team=tim
        life=lajf love=low world=łorld home=hołm house=hałs work=łork job=dżob school=skul
        money=mani way=łej thing=fing things=fingz place=plejs part=part end=end name=nejm
        game=gejm show=szoł story=stori music=mjuzyk book=buk movie=muwi news=njuz phone=fołn
        car=kar city=syti street=strit food=fud coffee=kofi water=łoter party=parti
        go=goł going=gołing get=get got=got make=mejk made=mejd take=tejk come=kam see=si
        look=luk know=noł think=fink want=łont need=nid like=lajk feel=fil say=sej said=sed
        tell=tel give=giw find=fajnd keep=kip let=let put=put mean=min try=traj call=kol
        play=plej run=ran move=muw live=lyw believe=bilyw help=help start=start stop=stop
        read=rid write=rajt watch=łocz buy=baj wait=łejt stay=stej miss=mys enjoy=indżoj
        must-have=mast-hew
        doing=duing coming=kaming looking=luking making=mejking working=łorking getting=geting
        luck=lak inclusive=inkluziw
        everything=ewrifing something=samfing nothing=nafing anything=enifing everyone=ewriłan
        someone=samłan nobody=nołbodi
    """.trimIndent().split(Regex("""\s+""")).associate { it.substringBefore('=') to it.substringAfter('=') }

    // Zapisy identyczne z polskimi słowami: same nie świadczą o tym, że fragment jest angielski
    private val AMBIGUOUS = setOf(
        "i", "a", "to", "on", "do", "no", "my", "we", "or", "but", "one", "man", "go", "me",
        "so", "be", "he", "most", "not", "now", "by", "an", "am", "car", "boy", "part", "stop",
        "start", "let", "put", "boss", "show", "party", "real", "list",
    )

    // Na brzegu zwrotu to zwykle polskie słowa ("to all inclusive"), więc ich nie ruszamy
    private val POLISH_AT_EDGE = setOf("to", "no", "a", "on", "do")

    // Na tyle charakterystyczne, że można je zamieniać także pojedynczo
    private val STANDALONE = setOf("hello", "thanks", "sorry", "please", "happy")

    private val WORD = Regex("""(?<![\p{L}\d'’\-./@])[A-Za-z]+(?:['’\-][A-Za-z]+)?(?![\p{L}\d'’\-@]|\.\p{L})""")
    private val GLUE = Regex("""[ \t]*,?[ \t]+""")

    fun transcribe(text: String, protectedWords: Set<String>, wrap: (String) -> String): String {
        val runs = ArrayList<MutableList<MatchResult>>()
        var previous: MatchResult? = null
        for (match in WORD.findAll(text)) {
            val word = match.value.lowercase().replace('’', '\'')
            if (word !in LEXICON || word in protectedWords) {
                previous = null
                continue
            }
            val last = previous
            if (last != null && GLUE.matches(text.substring(last.range.last + 1, match.range.first))) {
                runs.last() += match
            } else {
                runs += mutableListOf(match)
            }
            previous = match
        }

        val out = StringBuilder(text)
        for (run in runs.asReversed()) {
            val words = run.map { it.value.lowercase().replace('’', '\'') }
            val strong = words.count { it !in AMBIGUOUS }
            val isEnglish = strong >= 2 || (words.size >= 3 && strong >= 1) || words.singleOrNull() in STANDALONE ||
                (words.size >= 2 && words.any { '\'' in it })
            if (!isEnglish) continue
            var first = 0
            var end = run.size
            while (first < end && words[first] in POLISH_AT_EDGE) first++
            while (end > first && words[end - 1] in POLISH_AT_EDGE) end--
            for (i in (first until end).reversed()) {
                val raw = run[i].value
                // Małe "i" to polski spójnik, angielskie "I" piszemy wielką literą
                if (raw == "i") continue
                var spoken = LEXICON.getValue(words[i])
                if (raw.first().isUpperCase()) spoken = spoken.replaceFirstChar { it.uppercaseChar() }
                out.replace(run[i].range.first, run[i].range.last + 1, wrap(spoken))
            }
        }
        return out.toString()
    }
}
