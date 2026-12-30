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
    if( params.index ) {
        ch_index = channel.fromPath(params.index)
    }
    else if( params.fasta ) {
        ch_index = INDEX().index
    }
    ALIGN(ch_index)
}
