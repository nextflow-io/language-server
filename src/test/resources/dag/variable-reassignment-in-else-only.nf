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
    if( params.skip_index ) {
        println 'skipping index'
    }
    else {
        ch_index = INDEX().index
    }
    ALIGN(ch_index)
}
