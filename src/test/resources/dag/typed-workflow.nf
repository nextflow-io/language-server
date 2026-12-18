nextflow.enable.types = true

params {
    input: Path
    flag: Boolean = false
}

process ALIGN {
    input:
    sample: Path

    output:
    bam: Path = file('out.bam')
    log: Path = file('log.txt')

    script:
    """
    echo ${sample}
    """
}

process COUNT {
    input:
    bam: Path

    output:
    file('count.txt')

    script:
    """
    echo ${bam}
    """
}

workflow ALIGN_ALL {
    take:
    samples: Channel<Path>
    flag: Boolean

    main:
    aligned = ALIGN(samples)
    other = flag ? aligned.bam : samples
    counts = COUNT(aligned.bam)

    emit:
    bams: Channel<Path> = aligned.bam.map { bam -> bam }
    other
    counts
}

workflow {
    main:
    samples = channel.of(params.input)
    r = ALIGN_ALL(samples, params.flag)
    total = r.bams.mix(r.other).mix(r.counts)

    publish:
    total = total
}

output {
    total: Channel<Path> {
        path '.'
    }
}
