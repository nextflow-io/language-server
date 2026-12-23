process INDEX {
    output:
    path 'index', emit: index

    script:
    """
    touch index
    """
}

process ALIGN {
    input:
    path index

    script:
    """
    ls ${index}
    """
}

workflow {
    ch_index = channel.empty()
    if( params.align ) {
        if( params.fasta ) {
            ch_index = INDEX().index
        }
    }
    ALIGN(ch_index)
}
