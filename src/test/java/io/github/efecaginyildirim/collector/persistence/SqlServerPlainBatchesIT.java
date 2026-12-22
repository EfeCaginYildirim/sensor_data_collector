package io.github.efecaginyildirim.collector.persistence;

/** The same without the driver's bulk copy, which a URL does not have to use. */
class SqlServerPlainBatchesIT extends SqlServerRepositoryIT {

    @Override
    String options() {
        return "";
    }
}
