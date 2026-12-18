workflow {
    main:
    ch = channel.of(1, 2)
    INNER(ch, params.flag)
    OUTER(INNER.out.result)
    INNER.out.versions | VIEW
}

workflow OUTER {
    take:
    x

    main:
    if( params.a )
        ch_y = PROC(x)
    else if( params.b )
        ch_y = PROC(x.map { v -> v * 2 })
    else
        ch_y = x
    ch_z = ch_y.flatMap { v -> [v, v] }

    emit:
    ch_z.mix(ch_y)
}

workflow INNER {
    take:
    ch
    flag

    main:
    ch_versions = channel.empty()
    PROC(ch)
    ch_versions = ch_versions.mix(PROC.out.versions)
    ch_result = flag ? PROC.out.value : ch

    emit:
    result = ch_result
    versions = ch_versions
}

process PROC {
    input:
    val x

    output:
    val x, emit: value
    path 'versions.yml', emit: versions

    script:
    """
    echo ${x}
    """
}

process VIEW {
    input:
    val x

    script:
    """
    echo ${x}
    """
}
