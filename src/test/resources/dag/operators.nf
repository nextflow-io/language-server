workflow {
    main:
    ch_input = params.input ?: channel.empty()
    ch_input | SPLIT
    SPLIT.out.parts.set { ch_parts }
    (ch_a, ch_b) = MERGE(ch_parts, params.flag ? SPLIT.out : channel.empty())
    EMIT_ALL(ch_a.mix(ch_b))

    publish:
    merged = EMIT_ALL.out
}

workflow EMIT_ALL {
    take:
    ch

    main:
    def ch_out = ch.map { v -> v }

    emit:
    ch_out
}

process SPLIT {
    input:
    val x

    output:
    val 'parts', emit: parts

    script:
    true
}

process MERGE {
    input:
    val parts
    val other

    output:
    val 'a'
    val 'b'

    script:
    true
}
