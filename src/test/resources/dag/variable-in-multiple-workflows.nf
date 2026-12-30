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

workflow FIRST {
    main:
    ch_index = INDEX().index
    ALIGN(ch_index)
}

workflow SECOND {
    take:
    build

    main:
    if( build ) {
        ch_index = INDEX().index
    }
    else {
        println 'skipping index'
    }

    emit:
    index = ch_index
}
